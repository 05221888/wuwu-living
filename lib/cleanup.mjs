/**
 * 清理 —— 内存与存储体检房间
 *
 * 只做两件事，且两件都讲真话：
 *   1. 内存：现在到底谁在占（真读 ps / vm_stat / swap），能不能结束（真跑 kill）；
 *   2. 存储：到底哪些地方占得多（真跑 du / df），哪些可以清（白名单里的路才动）。
 *
 * 设计底线（都是被「清理软件」骗出来的教训）：
 *   · 不编造「已释放 XX GB」——内存没有可一键清空的开关，能释放的只有进程；
 *   · 不把「缓存」说成「垃圾」——只清明确可重建的目录，且清单写死在这里，
 *     前端只能传 id，**永远不接受任意路径**，避免变成远程删文件的后门；
 *   · 删除分口径：缓存类直接删（会重建）、废纸篓与大文件移进 macOS 废纸篓（可找回）；
 *   · 每项如实返回成功/失败，单条失败不中断，也不伪装成整体成功。
 *
 * 接口：
 *   GET  /api/cleanup/state    -> 磁盘/内存摘要（轻量，首页与顶栏用）
 *   GET  /api/cleanup/memory   -> 内存组成 + 进程排行
 *   GET  /api/cleanup/storage  -> 磁盘 + 清理项 + 分布 + 大文件（扫描中就给进度）
 *   POST /api/cleanup/scan     -> 立即重扫
 *   POST /api/cleanup/clean    -> { ids:[], bigIds:[] } 执行清理
 *   POST /api/cleanup/kill     -> { pids:[] } 结束进程
 *   GET  /api/cleanup/history  -> 最近清理记录
 */
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import os from 'node:os';
import path from 'node:path';
import crypto from 'node:crypto';
import { execFile, execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { roomConfig } from './rooms.mjs';

export const meta = { id: 'cleanup', name: '清理', color: '#8C9EA8' };

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const HOME = os.homedir();
const TRASH_DIR = path.join(HOME, '.Trash');
const STATE_FILE = path.join(ROOT, 'runtime', 'cleanup.json');

const DEFAULTS = {
  /** 大文件的扫描目录（只读名字，绝不删目录本身） */
  bigDirs: ['Downloads', 'Desktop', 'Movies'],
  /** 多大算「大」 */
  bigMinMB: 300,
  bigMaxItems: 40,
  /** 占用分布要量的目录 */
  distDirs: [
    'Downloads', 'Desktop', 'Documents', 'Movies', 'Music', 'Pictures',
    'Library/Caches', 'Library/Application Support',
  ],
  duTimeoutMs: 45000,
  bigTimeoutMs: 20000,
};
const cfg = Object.assign({}, DEFAULTS, roomConfig('cleanup', DEFAULTS));

/* ───────────────────────── 通用 ───────────────────────── */

/** 跑一条系统命令，永不抛错：超时/不存在都变成 { ok:false, message } */
function run(cmd, args, timeout = 8000) {
  return new Promise((resolve) => {
    execFile(cmd, args, { timeout, maxBuffer: 16 * 1024 * 1024, killSignal: 'SIGKILL' }, (err, stdout, stderr) => {
      const killed = !!(err && (err.killed || err.signal));
      resolve({
        ok: !err,
        stdout: String(stdout || ''),
        stderr: String(stderr || ''),
        timedOut: killed,
        message: err ? (killed ? '命令超时' : (err.message || String(err))) : '',
      });
    });
  });
}

const kb = (n) => Number(n) * 1024;

/** 人类可读，页面也会自己格式化；这里只给数字 */
const num = (n) => (Number.isFinite(n) ? n : 0);

/** 目录/文件大小（du -sk），失败或超时返回 null —— 不猜 */
async function duSize(abs, timeout = cfg.duTimeoutMs) {
  const r = await run('du', ['-sk', abs], timeout);
  // du 遇到读不了子目录（TCC 保护的 CloudKit、FamilyCircle 等）会以非零码退出，
  // 但总计那一行照样会打出来 —— 不能因为退出码就判成「没量到」。
  if (r.timedOut) return null;
  const m = /^(\d+)\s/.exec(r.stdout.trim());
  return m ? kb(m[1]) : null;
}

/* ───────────────────────── 磁盘 ───────────────────────── */

/** 同步版 df（/api/status 每 8 秒会调一次 summary，不能在热路径上等异步） */
function dfSync() {
  try {
    const out = execFileSync('df', ['-k', '/System/Volumes/Data'], { encoding: 'utf8', timeout: 4000 });
    const lines = String(out).trim().split('\n');
    const parts = lines[lines.length - 1].trim().split(/\s+/);
    // Filesystem 1024-blocks Used Available Capacity iused ifree %iused Mounted
    const total = kb(parts[1]);
    const used = kb(parts[2]);
    const free = kb(parts[3]);
    if (!total) throw new Error('df 输出不认识');
    return { ok: true, total, used, free, percent: Math.round((used / total) * 1000) / 10, mount: '/System/Volumes/Data' };
  } catch {
    try {
      const s = fs.statfsSync('/');
      const total = Number(s.blocks) * Number(s.bsize);
      const free = Number(s.bavail) * Number(s.bsize);
      return { ok: true, total, used: total - free, free, percent: total ? Math.round(((total - free) / total) * 1000) / 10 : 0, mount: '/' };
    } catch (e) {
      return { ok: false, total: 0, used: 0, free: 0, percent: 0, message: '读不到磁盘容量：' + (e && e.message) };
    }
  }
}

/* ───────────────────────── 内存 ───────────────────────── */

let memCache = { t: 0, data: null };

function parseSwap(text) {
  const out = { total: 0, used: 0, free: 0, encrypted: /encrypted/.test(text) };
  const g = (k) => {
    const m = new RegExp(k + '\\s*=\\s*([\\d.]+)([MG])', 'i').exec(text);
    if (!m) return 0;
    return Number(m[1]) * (m[2].toUpperCase() === 'G' ? 1024 ** 3 : 1024 ** 2);
  };
  out.total = g('total');
  out.used = g('used');
  out.free = g('free');
  return out;
}

async function readMemory() {
  if (memCache.data && Date.now() - memCache.t < 3000) return memCache.data;

  const [sz, vms, sw] = await Promise.all([
    run('sysctl', ['-n', 'hw.memsize'], 3000),
    run('vm_stat', [], 5000),
    run('sysctl', ['-n', 'vm.swapusage'], 3000),
  ]);

  const total = Number(sz.stdout.trim()) || os.totalmem();
  const text = vms.stdout;
  const pm = /page size of (\d+) bytes/.exec(text);
  const ps = pm ? Number(pm[1]) : 4096;
  const pages = (label) => {
    const m = new RegExp('^' + label + ':\\s+(\\d+)\\.?\\s*$', 'm').exec(text);
    return m ? Number(m[1]) : 0;
  };

  const free = pages('Pages free');
  const active = pages('Pages active');
  const inactive = pages('Pages inactive');
  const speculative = pages('Pages speculative');
  const wired = pages('Pages wired down');
  const purgeable = pages('Pages purgeable');
  const anonymous = pages('Pages anonymous');
  const compressor = pages('Pages occupied by compressor');

  // 「已用」按活动监视器的口径近似：App 内存（匿名 - 可清除）+ 联动内存 + 压缩内存
  const appPages = Math.max(0, (anonymous || active) - purgeable);
  const used = (appPages + wired + compressor) * ps;
  const swap = parseSwap(sw.stdout);
  const ratio = total ? used / total : 0;

  let level = '宽松';
  if (ratio >= 0.9) level = '吃紧';
  else if (ratio >= 0.78) level = '偏紧';
  else if (ratio >= 0.62) level = '正常';
  // 交换区真的在用，说明物理内存不够了；这比百分比更能说明问题
  const swapTight = swap.total > 0 && swap.used / swap.total > 0.15;
  // 交换区已经在扛主力时，不能因为「百分比还不到 78%」就说它正常
  if (swapTight && level === '正常') level = '偏紧';

  const data = {
    ok: true,
    total,
    used: Math.round(used),
    free: Math.max(0, Math.round(total - used)),
    percent: Math.round(ratio * 1000) / 10,
    level,
    swapTight,
    swap,
    parts: {
      app: Math.round(appPages * ps),
      wired: Math.round(wired * ps),
      compressed: Math.round(compressor * ps),
      cached: Math.round((inactive + speculative + free) * ps),
      purgeable: Math.round(purgeable * ps),
    },
    pageSize: ps,
    note: 'macOS 会自己回收可清除内存；这里能真正释放的只有进程。',
  };
  memCache = { t: Date.now(), data };
  return data;
}

/* ───────────────────────── 进程 ───────────────────────── */

/** 这些名字不允许从客厅结束：动了不是「清理」，是把系统弄坏 */
const PROTECTED = new Set([
  'kernel_task', 'launchd', 'WindowServer', 'loginwindow', 'Dock', 'Finder',
  'SystemUIServer', 'ControlCenter', 'NotificationCenter', 'Spotlight',
  'mds', 'mds_stores', 'mds_worker', 'mdworker', 'mdworker_shared',
  'coreaudiod', 'syslogd', 'powerd', 'configd', 'securityd', 'opendirectoryd',
  'UserEventAgent', 'cfprefsd', 'distnoted', 'sharingd', 'bluetoothd',
  'backupd', 'fseventsd', 'diskarbitrationd', 'watchdogd', 'runningboardd',
  'launchservicesd', 'tccd', 'secd', 'symptomsd', 'nesessionmanager',
  'airportd', 'WiFiAgent', 'hidd', 'corebrightnessd', 'cloudd', 'bird',
]);

/** 从 /Applications/Xxx.app/Contents/MacOS/Xxx 里取出 Xxx */
function prettyName(comm) {
  const s = String(comm || '');
  const m = /([^/]+)\.app\/Contents\/MacOS\//.exec(s);
  if (m) return m[1];
  const base = s.split('/').filter(Boolean).pop() || s;
  return base.replace(/\.app$/, '');
}

/**
 * 系统进程词典：英文进程名 → 中文名 + 一句话用途。
 * 只写能确认的：写错比不写更糟，用户会照着「清理」。
 */
const GLOSSARY = {
  kernel_task: ['系统内核', '管硬件与内存分配，它占内存是正常的，不能结束'],
  launchd: ['启动总管', '系统的 1 号进程，所有服务都由它拉起'],
  WindowServer: ['画面合成', '所有窗口和动画都从这里出图，结束会直接退出登录'],
  loginwindow: ['登录窗口', '锁屏与登录界面'],
  Dock: ['程序坞', '屏幕下方那条图标栏'],
  Finder: ['访达', '文件管理器，桌面也是它'],
  SystemUIServer: ['菜单栏', '屏幕右上角的图标归它管'],
  ControlCenter: ['控制中心', '菜单栏里的开关面板'],
  NotificationCenter: ['通知中心', '横幅通知与右侧小组件'],
  Spotlight: ['聚焦搜索', '⌘ 空格 那个搜索'],
  mds: ['聚焦索引', '给文件建搜索索引'],
  mds_stores: ['聚焦索引存储', '存聚焦搜索的索引数据'],
  mdworker_shared: ['聚焦索引助手', '扫描文件、更新索引'],
  coreaudiod: ['音频服务', '所有声音的底层通道'],
  syslogd: ['系统日志', '记录系统事件'],
  powerd: ['电源管理', '睡眠、唤醒、电池策略'],
  configd: ['网络配置', '网络与系统配置守护'],
  securityd: ['钥匙串与权限', '保存密码、校验权限'],
  opendirectoryd: ['账户目录', '用户账户与目录服务'],
  UserEventAgent: ['用户事件代理', '处理系统级事件通知'],
  cfprefsd: ['偏好设置', '读写各个 App 的设置文件'],
  distnoted: ['通知转发', '进程之间的通知通道'],
  sharingd: ['隔空投送与接力', 'AirDrop、Handoff'],
  bluetoothd: ['蓝牙', '蓝牙连接管理'],
  backupd: ['时间机器备份', 'Time Machine 正在备份'],
  fseventsd: ['文件变更监听', '监视磁盘上的文件变化'],
  diskarbitrationd: ['磁盘挂载', '插拔磁盘、挂载卷'],
  runningboardd: ['进程调度', '管理 App 的启动与生命周期'],
  launchservicesd: ['应用注册', '记录 App 能打开哪些文件'],
  tccd: ['隐私权限', '相机、麦克风、屏幕录制这些授权'],
  secd: ['安全服务', '证书与安全策略'],
  symptomsd: ['网络诊断', '判断网络卡在哪一段'],
  airportd: ['Wi-Fi', '无线网络守护'],
  WiFiAgent: ['Wi-Fi 菜单', '菜单栏里的 Wi-Fi 控制'],
  hidd: ['输入设备', '键盘、鼠标、触控板'],
  cloudd: ['iCloud 同步', '云盘与钥匙串同步'],
  bird: ['iCloud 文件', 'iCloud Drive 的文件同步'],
  universalaccessd: ['辅助功能', '缩放、朗读等无障碍服务'],
  WindowManager: ['窗口管理', '台前调度与窗口布局'],
  TextInputMenuAgent: ['输入法菜单', '菜单栏里的输入法切换'],
  node: ['Node.js 进程', '客厅、媒体服务这类 JavaScript 服务在跑'],
  AppleSpell: ['拼写检查', '输入框里给拼错的单词画红线'],
  mdworker: ['聚焦索引助手', '扫描文件、更新搜索索引'],
  'reader-searchd': ['阅读检索服务', '后台的搜索与检索服务'],
  'opencode-cli': ['编程命令行工具', '在终端里跑的编程类 CLI'],
  adb: ['安卓调试桥', '投屏时用来连手机'],
  scrcpy: ['投屏程序', '把手机画面投到 Mac'],
  sshd: ['远程登录', 'SSH 服务'],
};

/** 常见应用的中文名（lsappinfo 拿不到时兜底；helper 进程只能靠它认主） */
const APP_ZH = {
  Doubao: '豆包',
  'Doubao Browser': '豆包浏览器',
  'Google Chrome': 'Chrome 浏览器',
  'Google Chrome Helper': 'Chrome 浏览器',
  WeType: '微信输入法',
  'DeepSeek Harness': 'DeepSeek 桌面端',
  WeChat: '微信',
  QQ: 'QQ',
  Safari: 'Safari 浏览器',
  Finder: '访达',
  Terminal: '终端',
  iTerm2: 'iTerm 终端',
  Code: 'Visual Studio Code',
  Music: '音乐',
  Photos: '照片',
  Notes: '备忘录',
  Mail: '邮件',
  Messages: '信息',
  Calendar: '日历',
  Preview: '预览',
  'Activity Monitor': '活动监视器',
  'System Settings': '系统设置',
  'Microsoft Word': 'Word',
  'Microsoft Excel': 'Excel',
  'Microsoft PowerPoint': 'PowerPoint',
};

const hasChinese = (s) => /[\u4e00-\u9fa5]/.test(String(s || ''));

/** 一个进程在应用里扮演什么角色 */
function roleOf(name, comm) {
  const n = String(name || '');
  if (/Helper \(Renderer\)/i.test(n)) return '网页渲染进程';
  if (/Helper \(GPU\)/i.test(n)) return '图形渲染进程';
  if (/Helper \(Plugin\)/i.test(n)) return '插件进程';
  if (/Helper \(Utility\)/i.test(n)) return '后台工具进程';
  if (/Helper/i.test(n)) return '辅助进程';
  if (/\.app\/Contents\/MacOS\//.test(String(comm || ''))) return '主程序';
  if (/^com\.apple\./i.test(n)) return '系统组件';
  return '命令行工具';
}

/**
 * lsappinfo list 能给出运行中应用的中文显示名（「控制中心」「访达」）。
 * ps 的 comm 只有英文可执行名，光看它用户认不出来 —— 这两份数据拼起来才够读。
 */
let lsCache = { t: 0, byPid: new Map(), byPath: [] };

async function appDisplayNames() {
  if (Date.now() - lsCache.t < 8000) return lsCache;
  const r = await run('lsappinfo', ['list'], 6000);
  const byPid = new Map();
  const byPath = [];
  let cur = null;
  const save = () => {
    if (!cur) return;
    if (cur.pid) byPid.set(cur.pid, cur.name);
    if (cur.path) byPath.push([cur.path, cur.name]);
  };
  for (const line of String(r.stdout).split('\n')) {
    const head = /^\s*\d+\)\s+"([^"]+)"/.exec(line);
    if (head) { save(); cur = { name: head[1], pid: 0, path: '' }; continue; }
    if (!cur) continue;
    const pd = /pid\s*=\s*(\d+)/.exec(line);
    if (pd) cur.pid = Number(pd[1]);
    const bp = /bundle path="([^"]+)"/.exec(line);
    if (bp) cur.path = bp[1];
  }
  save();
  lsCache = { t: Date.now(), byPid, byPath };
  return lsCache;
}

/** 中文显示名：应用词典 > lsappinfo（pid）> lsappinfo（app 路径前缀）> 系统词典 > 原名 */
function zhNameOf(pid, comm, name, ls) {
  const base = String(name).replace(/\s+Helper.*$/i, '').replace(/^com\.apple\./i, '');
  if (APP_ZH[name]) return APP_ZH[name];
  if (APP_ZH[base]) return APP_ZH[base];
  const direct = ls.byPid.get(pid);
  if (direct && hasChinese(direct)) return direct;
  let best = null;
  for (const [p, n] of ls.byPath) {
    if (!hasChinese(n)) continue;
    if (comm === p || comm.startsWith(p + '/')) {
      if (!best || p.length > best[0].length) best = [p, n];
    }
  }
  if (best) return best[1];
  if (GLOSSARY[name]) return GLOSSARY[name][0];
  if (direct) return direct;
  if (/^python[\d.]*$/.test(base)) return 'Python 脚本';
  if (/^[a-z0-9_.]+$/.test(base) && /^[a-z]/.test(base)) return base;
  return base;
}

async function listProcesses() {
  const [r, ls] = await Promise.all([
    run('ps', ['-axo', 'pid=,ppid=,user=,pcpu=,rss=,comm='], 7000),
    appDisplayNames().catch(() => ({ byPid: new Map(), byPath: [] })),
  ]);
  if (!r.ok) return { ok: false, list: [], message: r.message || 'ps 读不到进程列表' };
  const rows = [];
  for (const line of r.stdout.split('\n')) {
    const m = /^\s*(\d+)\s+(\d+)\s+(\S+)\s+([\d.]+)\s+(\d+)\s+(.+)$/.exec(line);
    if (!m) continue;
    const pid = Number(m[1]);
    const comm = m[6];
    const name = prettyName(comm);
    const user = m[3];
    const isSystem = /^_/.test(user) || user === 'root';
    const g = GLOSSARY[name];
    rows.push({
      pid,
      ppid: Number(m[2]),
      user,
      cpu: Number(m[4]) || 0,
      rss: kb(m[5]),
      name,
      zh: zhNameOf(pid, comm, name, ls),
      role: (PROTECTED.has(name) || isSystem) ? '系统服务' : roleOf(name, comm),
      gloss: g ? g[1] : '',
      path: comm,
      system: isSystem,
      protected: PROTECTED.has(name) || pid <= 1,
    });
  }
  rows.sort((a, b) => b.rss - a.rss);
  const totalRss = rows.reduce((s, p) => s + p.rss, 0);
  // 自己与父进程永远不可结束
  const self = new Set([process.pid, process.ppid]);
  for (const p of rows) if (self.has(p.pid)) p.protected = true;
  return { ok: true, list: rows, total: rows.length, totalRss, selfPids: [...self] };
}

/* ───────────────────────── 可清理项（白名单） ───────────────────────── */

const TARGETS = [
  {
    id: 'caches', name: '用户缓存', rel: 'Library/Caches', mode: 'contents', risk: 'safe',
    desc: '各类 App 的临时缓存，删掉会按需重建；不碰账号与文稿。',
  },
  {
    id: 'logs', name: '应用日志', rel: 'Library/Logs', mode: 'contents', risk: 'safe',
    desc: '崩溃与运行日志，只在事后排查时有用。',
  },
  {
    id: 'xcode-derived', name: 'Xcode 编译缓存', rel: 'Library/Developer/Xcode/DerivedData', mode: 'contents', risk: 'safe',
    desc: '索引与编译中间产物，下次编译自动重建（首次会慢一点）。',
  },
  {
    id: 'xcode-device', name: 'Xcode 真机支持包', rel: 'Library/Developer/Xcode/iOS DeviceSupport', mode: 'contents', risk: 'careful',
    desc: '各 iOS 版本的符号文件；删掉后首次连真机会重新拷贝，比较慢。',
  },
  {
    id: 'npm', name: 'npm 缓存', rel: '.npm/_cacache', mode: 'contents', risk: 'safe',
    desc: '下载过的包，再装依赖时需要重新下载。',
  },
  {
    id: 'trash', name: '废纸篓', rel: '.Trash', mode: 'contents', risk: 'delete',
    desc: '清空后无法恢复。放在废纸篓里的东西，是你自己删过的。',
  },
  {
    id: 'hub-thumbs', name: '客厅缩略图缓存', abs: path.join(ROOT, 'runtime', 'photos', 'thumbs'), mode: 'contents', risk: 'safe',
    desc: '相册缩略图，重新扫描会再生成。',
  },
  {
    id: 'hub-posters', name: '影库海报缓存', abs: path.join(ROOT, 'runtime', 'library', 'posters'), mode: 'contents', risk: 'safe',
    desc: '豆瓣海报本地副本，打开媒体库会重新下载。',
  },
  {
    id: 'hub-covers', name: '追更封面缓存', abs: path.join(ROOT, 'runtime', 'calendar', 'covers'), mode: 'contents', risk: 'safe',
    desc: '订阅封面与番剧图，刷新追更时会重新取。',
  },
];

const targetAbs = (t) => (t.abs ? t.abs : path.join(HOME, t.rel));

/** 允许清理的范围：HOME 之内 */
function insideHome(abs) {
  const p = path.resolve(abs);
  return p.startsWith(HOME + path.sep);
}

/** 用户的六个内容根目录本身（可以量，但绝不能整个删） */
const USER_ROOTS = ['Desktop', 'Documents', 'Movies', 'Music', 'Pictures', 'Downloads']
  .map((d) => path.join(HOME, d));
const isUserRoot = (abs) => USER_ROOTS.includes(path.resolve(abs));

/** 大文件的允许范围：只认配置里的扫描目录 */
async function insideBigDirs(abs) {
  let real;
  try { real = await fsp.realpath(path.resolve(abs)); } catch { return false; }
  for (const d of cfg.bigDirs) {
    const dir = path.isAbsolute(d) ? d : path.join(HOME, d);
    let base;
    try { base = await fsp.realpath(dir); } catch { continue; }
    if (real === base || real.startsWith(base + path.sep)) return true;
  }
  return false;
}

/* ───────────────────────── 扫描 ───────────────────────── */

const S = {
  running: false,
  t: 0,
  startedAt: 0,
  done: 0,
  total: 0,
  current: '',
  error: '',
  data: null,
};

let bigIndex = new Map(); // id -> { path, size, name }

async function scanBigFiles() {
  const minBytes = Number(cfg.bigMinMB) * 1024 * 1024;
  const out = [];
  const started = Date.now();

  async function walk(dir, depth) {
    if (Date.now() - started > Number(cfg.bigTimeoutMs)) return;
    let entries;
    try { entries = await fsp.readdir(dir, { withFileTypes: true }); } catch { return; }
    for (const e of entries) {
      if (Date.now() - started > Number(cfg.bigTimeoutMs)) return;
      const abs = path.join(dir, e.name);
      if (e.isSymbolicLink()) continue;
      if (e.isDirectory()) {
        if (depth > 0) await walk(abs, depth - 1);
        continue;
      }
      if (!e.isFile()) continue;
      let st = null;
      try { st = await fsp.lstat(abs); } catch { continue; }
      if (st.size < minBytes) continue;
      out.push({ path: abs, name: e.name, size: st.size, mtime: st.mtimeMs });
    }
  }

  for (const d of cfg.bigDirs) {
    const dir = path.isAbsolute(d) ? d : path.join(HOME, d);
    await walk(dir, 3);
  }
  out.sort((a, b) => b.size - a.size);
  bigIndex = new Map();
  return out.slice(0, Number(cfg.bigMaxItems)).map((f) => {
    const id = 'big_' + crypto.createHash('sha1').update(f.path).digest('hex').slice(0, 12);
    bigIndex.set(id, f);
    return { id, name: f.name, path: f.path, size: f.size, mtime: f.mtime };
  });
}

/** 并发池：du 是 IO 活，串行量九个目录要等很久；并发 3 个既快又不至于把磁盘打满 */
async function pool(list, limit, fn) {
  let i = 0;
  const workers = Array.from({ length: Math.min(limit, list.length) }, async () => {
    while (i < list.length) {
      const k = i;
      i += 1;
      await fn(list[k], k);
    }
  });
  await Promise.all(workers);
}

async function scanAll() {
  if (S.running) return;
  S.running = true;
  S.startedAt = Date.now();
  S.done = 0;
  S.error = '';
  const targets = TARGETS.filter((t) => insideHome(targetAbs(t)));
  const distDirs = cfg.distDirs
    .map((d) => ({ label: path.basename(d), abs: path.isAbsolute(d) ? d : path.join(HOME, d) }))
    .filter((d) => insideHome(d.abs));
  S.total = targets.length + distDirs.length + 1;

  try {
    const items = new Array(targets.length);
    await pool(targets, 3, async (t, idx) => {
      S.current = t.name;
      const abs = targetAbs(t);
      let exists = true;
      try { await fsp.stat(abs); } catch { exists = false; }
      if (!exists) {
        items[idx] = {
          id: t.id, name: t.name, desc: t.desc, risk: t.risk, mode: t.mode,
          path: abs.replace(HOME, '~'), size: 0, note: '这台机器上没有这个目录',
        };
        S.done += 1;
        return;
      }
      const size = await duSize(abs);
      items[idx] = {
        id: t.id, name: t.name, desc: t.desc, risk: t.risk, mode: t.mode,
        path: abs.replace(HOME, '~'),
        size: size == null ? null : num(size),
        note: size == null ? '没量到（没权限或超时）' : '',
      };
      S.done += 1;
    });

    const dist = new Array(distDirs.length);
    await pool(distDirs, 3, async (d, idx) => {
      S.current = d.label;
      const size = await duSize(d.abs);
      dist[idx] = { name: d.label, path: d.abs.replace(HOME, '~'), size };
      S.done += 1;
    });

    S.current = '大文件';
    const big = await scanBigFiles();
    S.done += 1;

    const disk = dfSync();
    const data = {
      ts: Date.now(),
      disk,
      items,
      dist: dist.sort((a, b) => (b.size || 0) - (a.size || 0)),
      big,
      bigMinMB: Number(cfg.bigMinMB),
      bigDirs: cfg.bigDirs.map((d) => (path.isAbsolute(d) ? d : '~/' + d)),
      cleanable: items.reduce((s, x) => s + (x.size || 0), 0),
    };
    S.data = data;
    S.t = Date.now();
    S.current = '';
    saveState();
  } catch (e) {
    S.error = e && e.message ? e.message : String(e);
  } finally {
    S.running = false;
  }
}

function saveState() {
  try {
    fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
    const slim = {
      history: history.slice(0, 30),
      lastScan: S.data ? {
        ts: S.data.ts,
        disk: S.data.disk,
        items: S.data.items,
        dist: S.data.dist,
        big: S.data.big,
        cleanable: S.data.cleanable,
      } : null,
    };
    fs.writeFileSync(STATE_FILE, JSON.stringify(slim, null, 2));
  } catch {}
}

let history = [];
function loadState() {
  try {
    const j = JSON.parse(fs.readFileSync(STATE_FILE, 'utf8')) || {};
    history = Array.isArray(j.history) ? j.history : [];
    if (j.lastScan && j.lastScan.items) {
      S.data = Object.assign({}, j.lastScan, { fromCache: true });
      S.t = Number(j.lastScan.ts) || 0;
      for (const b of (S.data.big || [])) bigIndex.set(b.id, b);
    }
  } catch {}
}

/* ───────────────────────── 清理 ───────────────────────── */

/** 移到废纸篓：同卷 rename 瞬时，跨卷退回复制；重名加序号，绝不覆盖 */
async function moveToTrash(abs) {
  await fsp.mkdir(TRASH_DIR, { recursive: true });
  const base = path.basename(abs);
  const ext = path.extname(base);
  const stem = base.slice(0, base.length - ext.length);
  let target = path.join(TRASH_DIR, base);
  for (let i = 2; ; i += 1) {
    try { await fsp.lstat(target); } catch { break; }
    if (i > 999) throw new Error('废纸篓里同名文件太多，先清一次');
    target = path.join(TRASH_DIR, `${stem} ${i}${ext}`);
  }
  try {
    await fsp.rename(abs, target);
  } catch (e) {
    if (e && e.code === 'EXDEV') {
      await fsp.copyFile(abs, target);
      await fsp.unlink(abs);
    } else {
      throw e;
    }
  }
  return target;
}

async function emptyDir(abs) {
  let entries;
  try {
    entries = await fsp.readdir(abs);
  } catch (e) {
    if (e && e.code === 'ENOENT') return { ok: true, removed: 0, failed: [] };
    return { ok: false, removed: 0, failed: [{ name: path.basename(abs), message: e.message }] };
  }
  let removed = 0;
  const failed = [];
  for (const name of entries) {
    const p = path.join(abs, name);
    try {
      await fsp.rm(p, { recursive: true, force: true, maxRetries: 1 });
      removed += 1;
    } catch (e) {
      failed.push({ name, message: (e && e.message) || String(e) });
    }
  }
  return { ok: failed.length === 0, removed, failed };
}

async function cleanOne(t, beforeSize) {
  const abs = targetAbs(t);
  if (!insideHome(abs) || isUserRoot(abs)) {
    return { id: t.id, name: t.name, ok: false, freed: 0, message: '不在允许清理的范围内' };
  }
  let st = null;
  try { st = await fsp.lstat(abs); } catch { st = null; }
  if (!st) return { id: t.id, name: t.name, ok: true, freed: 0, message: '本来就不存在' };
  if (!st.isDirectory()) return { id: t.id, name: t.name, ok: false, freed: 0, message: '目标不是目录，拒绝处理' };

  // 现量一次清前体积：扫描数据可能是几分钟前的，甚至刚被别的清理刷成 0，
  // 直接拿它当被减数会出现「明明删了 1.9 GB，却报已释放 0 B」。
  const measured = await duSize(abs, 20000);
  const before = measured != null ? measured : beforeSize;
  const r = await emptyDir(abs);
  // 用「清前 - 清后」算释放量：比逐个文件累加更接近磁盘实际变化
  const after = await duSize(abs, 20000);
  let freed = 0;
  if (before != null && after != null) freed = Math.max(0, before - after);
  return {
    id: t.id, name: t.name, ok: r.ok,
    freed,
    failed: r.failed.slice(0, 8),
    failedCount: r.failed.length,
    message: r.failed.length ? `${r.failed.length} 个文件没删掉（可能正在被使用）` : '',
  };
}

async function cleanBig(id) {
  const f = bigIndex.get(id);
  if (!f) return { id, name: id, ok: false, freed: 0, message: '这条大文件记录已过期，重新扫描后再试' };
  if (!(await insideBigDirs(f.path))) {
    return { id, name: f.name, ok: false, freed: 0, message: '不在允许的范围（只处理下载/桌面/影片里的文件）' };
  }
  let st = null;
  try { st = await fsp.lstat(f.path); } catch { return { id, name: f.name, ok: true, freed: 0, message: '文件已经不在' }; }
  if (!st.isFile()) return { id, name: f.name, ok: false, freed: 0, message: '不是普通文件，拒绝处理' };
  try {
    await moveToTrash(f.path);
    return { id, name: f.name, ok: true, freed: st.size, message: '已移到废纸篓' };
  } catch (e) {
    return { id, name: f.name, ok: false, freed: 0, message: '移到废纸篓失败：' + ((e && e.message) || e) };
  }
}

/**
 * 清理任务：POST 立即返回 job，页面轮询进度。
 * 之前是一次请求等到全部清完 —— 清 5.7 GB 缓存时要干等几十秒，
 * 页面只有一个「清理中…」按钮，用户不知道卡住还是在干活。
 */
let job = null;

async function runCleanJob(j, ids, bigIds) {
  try {
    for (const id of ids) {
      const t = TARGETS.find((x) => x.id === id);
      if (!t) {
        j.results.push({ id, name: id, ok: false, freed: 0, message: '没有这个清理项' });
        j.done += 1;
        continue;
      }
      j.current = t.name;
      const known = S.data && S.data.items ? (S.data.items.find((x) => x.id === id) || {}).size : null;
      const r = await cleanOne(t, known == null ? null : known);
      j.results.push(r);
      j.done += 1;
      j.freed += r.freed || 0;
    }
    for (const id of bigIds) {
      const f = bigIndex.get(id);
      j.current = f ? f.name : '大文件';
      const r = await cleanBig(id);
      j.results.push(r);
      j.done += 1;
      j.freed += r.freed || 0;
    }

    const disk = dfSync();
    const entry = {
      ts: Date.now(),
      freed: j.freed,
      diskFree: disk.free,
      items: j.results.map((r) => ({ name: r.name, freed: r.freed, ok: r.ok })),
      took: Date.now() - j.started,
    };
    history.unshift(entry);
    history = history.slice(0, 30);

    // 清完不把整页数据清空：只重算动过的那几项，页面不用等一次全盘扫描。
    // （之前这里置 null，紧接着重扫；扫描没跟上时「可清理」会突然掉好几 GB，
    //   看起来像删了别的东西 —— 实际只是 caches 那项还没量完。）
    if (S.data && Array.isArray(S.data.items)) {
      for (const t of TARGETS) {
        if (!ids.includes(t.id)) continue;
        const it = S.data.items.find((x) => x.id === t.id);
        if (!it) continue;
        const s = await duSize(targetAbs(t), 20000);
        it.size = s;
        it.note = s == null ? '没量到（没权限或超时）' : '';
      }
      const gone = new Set(j.results.filter((r) => r.ok).map((r) => r.id));
      S.data.big = (S.data.big || []).filter((b) => !gone.has(b.id));
      S.data.disk = disk;
      S.data.cleanable = S.data.items.reduce((s, x) => s + (x.size || 0), 0);
      S.data.ts = Date.now();
      S.t = Date.now();
    }
    saveState();

    // 半分钟后再做一次全盘校准，不挡界面
    setTimeout(() => { if (!S.running) void scanAll(); }, 30000);

    j.disk = disk;
    j.ok = j.results.some((r) => r.ok);
    j.message = j.results.every((r) => !r.ok) ? '一项都没清掉' : '';
  } catch (e) {
    j.error = (e && e.message) || String(e);
  } finally {
    j.running = false;
    j.finishedAt = Date.now();
    j.current = '';
  }
}

/* ───────────────────────── 路由 ───────────────────────── */

function json(ctx, code, obj) { return ctx.json(code, obj); }

export async function handle(ctx) {
  const p = ctx.p;

  if (p === '/api/cleanup/state' || p === '/api/cleanup/memory') {
    const mem = await readMemory();
    if (p === '/api/cleanup/memory') {
      const procs = await listProcesses();
      return json(ctx, 200, {
        ok: true,
        memory: mem,
        processes: procs.list.slice(0, 40),
        processTotal: procs.total || 0,
        processRss: procs.totalRss || 0,
        selfPids: procs.selfPids || [],
        note: '「系统」与受保护的进程不能从客厅结束；标了需要权限的，客厅也没有权限。',
      });
    }
    return json(ctx, 200, { ok: true, memory: mem, disk: dfSync(), cleanable: (S.data && S.data.cleanable) || 0 });
  }

  if (p === '/api/cleanup/storage') {
    const fresh = S.data && Date.now() - S.t < 5 * 60 * 1000;
    if (!S.running && !fresh) void scanAll();
    return json(ctx, 200, {
      ok: true,
      scanning: S.running,
      progress: S.total ? { done: S.done, total: S.total, current: S.current } : null,
      error: S.error || '',
      data: S.data,
      disk: (S.data && S.data.disk) || dfSync(),
      cleanable: (S.data && S.data.cleanable) || 0,
      age: S.t ? Date.now() - S.t : null,
    });
  }

  if (p === '/api/cleanup/scan' && ctx.method === 'POST') {
    if (S.running) return json(ctx, 202, { ok: true, scanning: true, progress: { done: S.done, total: S.total, current: S.current } });
    S.data = null;
    void scanAll();
    return json(ctx, 202, { ok: true, scanning: true });
  }

  if (p === '/api/cleanup/clean' && ctx.method === 'POST') {
    let b = {};
    try { b = await ctx.body(); } catch { return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' }); }
    const ids = Array.isArray(b.ids) ? b.ids.filter((x) => typeof x === 'string') : [];
    const bigIds = Array.isArray(b.bigIds) ? b.bigIds.filter((x) => typeof x === 'string') : [];
    if (!ids.length && !bigIds.length) return json(ctx, 400, { ok: false, message: '没有选中要清理的项' });
    if (ids.length + bigIds.length > 60) return json(ctx, 400, { ok: false, message: '一次最多清 60 项' });
    if (job && job.running) return json(ctx, 409, { ok: false, message: '上一次清理还没结束', job });
    const j = {
      id: 'cj' + Date.now(),
      running: true,
      total: ids.length + bigIds.length,
      done: 0,
      current: '',
      freed: 0,
      results: [],
      started: Date.now(),
      finishedAt: 0,
      disk: null,
      ok: false,
      message: '',
      error: '',
    };
    job = j;
    void runCleanJob(j, ids, bigIds); // 立刻返回，页面轮询进度
    return json(ctx, 202, { ok: true, job: j.id, total: j.total });
  }

  // 清理进度：页面每 600ms 问一次；刷新页面也能接上（job 在内存里）
  if (p === '/api/cleanup/clean-status') {
    return json(ctx, 200, {
      ok: true,
      job: job ? {
        id: job.id, running: job.running, total: job.total, done: job.done,
        current: job.current, freed: job.freed, results: job.results,
        started: job.started, finishedAt: job.finishedAt,
        disk: job.disk, ok: job.ok === true, message: job.message, error: job.error,
      } : null,
    });
  }

  if (p === '/api/cleanup/kill' && ctx.method === 'POST') {
    let b = {};
    try { b = await ctx.body(); } catch { return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' }); }
    const pids = (Array.isArray(b.pids) ? b.pids : [b.pid]).map(Number).filter((x) => Number.isInteger(x) && x > 1);
    if (!pids.length) return json(ctx, 400, { ok: false, message: '没有指定进程' });
    if (pids.length > 20) return json(ctx, 400, { ok: false, message: '一次最多结束 20 个进程' });
    // 默认 SIGTERM（应用自己收尾）；force 才 SIGKILL，前端必须在二次确认里说清代价
    const force = b.force === true;
    const procs = await listProcesses();
    const byPid = new Map(procs.list.map((x) => [x.pid, x]));
    const done = [];
    const failed = [];
    for (const pid of pids) {
      const info = byPid.get(pid);
      if (!info) { failed.push({ pid, message: '进程已经不在了' }); continue; }
      if (info.protected) { failed.push({ pid, name: info.name, message: '这条进程受保护，不能从客厅结束' }); continue; }
      try {
        process.kill(pid, force ? 'SIGKILL' : 'SIGTERM');
        done.push({ pid, name: info.name, freed: info.rss });
      } catch (e) {
        const code = e && e.code;
        failed.push({
          pid, name: info.name,
          message: code === 'EPERM' ? '需要更高权限，客厅结束不了它' : (code === 'ESRCH' ? '进程已经不在了' : ((e && e.message) || String(e))),
        });
      }
    }
    memCache.t = 0;
    return json(ctx, 200, {
      ok: done.length > 0,
      done, failed,
      message: failed.length ? `${failed.length} 个没结束` : '',
    });
  }

  if (p === '/api/cleanup/history' && ctx.method === 'GET') {
    return json(ctx, 200, { ok: true, history: history.slice(0, 20) });
  }

  // 清掉的是「记录」，不是磁盘上的东西；列表页必须能删自己的列表
  if (p === '/api/cleanup/history/clear' && ctx.method === 'POST') {
    const n = history.length;
    history = [];
    saveState();
    return json(ctx, 200, { ok: true, cleared: n });
  }

  return false;
}

export async function summary() {
  const disk = dfSync();
  let mem = memCache.data;
  if (!mem) {
    // 首页每 8 秒来一次：第一次可以等，之后走缓存
    mem = await readMemory().catch(() => null);
  }
  const cleanable = (S.data && S.data.cleanable) || 0;
  return {
    ready: true,
    path: '/cleanup/',
    diskFree: disk.free || 0,
    diskTotal: disk.total || 0,
    diskPercent: disk.percent || 0,
    memPercent: mem ? mem.percent : 0,
    memUsed: mem ? mem.used : 0,
    memTotal: mem ? mem.total : 0,
    cleanable,
  };
}

export async function init() {
  loadState();
  // 启动后量一遍体积；但刚扫过就别重复扫（重启一次要等四十秒，没人想等）
  setTimeout(() => {
    if (S.running) return;
    if (S.data && Date.now() - S.t < 10 * 60 * 1000) return;
    void scanAll();
  }, 2500).unref?.();
}
