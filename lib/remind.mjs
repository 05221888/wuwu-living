/**
 * 提醒 —— 到点弹系统通知的房间
 *
 * 只做一件事：用户说「什么时候、提醒我什么」，到点真的在屏幕上弹出来。
 *
 * 设计取舍：
 *   · 通知走 macOS 自带的 osascript display notification，不装第三方工具；
 *     发出去归「终端 / 脚本编辑器」这个应用，所以第一次用要去
 *     系统设置 → 通知 里把它允许（页面会写清楚，不装作一定能弹）。
 *   · 时间在服务端算，不依赖页面开着 —— 客厅是 launchd 常驻进程，
 *     关掉浏览器也照样到点提醒。
 *   · 补发有边界：服务重启错过的、5 分钟以内的补弹一条；更早的直接记成
 *     「错过」，不半夜把你叫起来补昨天的提醒。
 *   · 一次性提醒触发后 stops（enabled=false）而不是删掉 —— 记录留着能看，
 *     想删是自己按删除。
 *
 * 接口：
 *   GET  /api/remind/list    -> { items, log, next, now, notify }
 *   POST /api/remind/add     -> { text, kind, at?, hh?, mm?, wd? }
 *   POST /api/remind/update  -> { id, patch:{ enabled?, text?, kind?, at?, hh?, mm?, wd? } }
 *   POST /api/remind/done    -> { id }        一次性：标成已提醒
 *   POST /api/remind/snooze  -> { id, minutes } 延后
 *   POST /api/remind/del     -> { id }
 *   POST /api/remind/test    -> 发一条测试通知
 *   POST /api/remind/log/clear
 */
import fs from 'node:fs';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { roomConfig } from './rooms.mjs';

export const meta = { id: 'remind', name: '提醒', color: '#C9A227' };

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const STATE_FILE = path.join(ROOT, 'runtime', 'remind.json');

const DEFAULTS = {
  /** 检查间隔：15 秒够准（人对分钟级的提醒不敏感），也不至于空转 */
  tickMs: 15000,
  /** 错过多久之内还补弹（再早就记成错过） */
  graceMs: 5 * 60 * 1000,
  /** 通知里正文最多多少字（macOS 横幅就那么大） */
  textMax: 120,
  logMax: 60,
  /** 默认延后多少分钟 */
  snoozeMin: 10,
};
const cfg = Object.assign({}, DEFAULTS, roomConfig('remind', DEFAULTS));

const WEEK_ZH = ['周日', '周一', '周二', '周三', '周四', '周五', '周六'];

const S = {
  items: [],
  log: [],
  loaded: false,
  timer: null,
  lastNotify: { ok: null, at: 0, message: '' },
};

/* ───────────────────────── 存储 ───────────────────────── */

function loadState() {
  try {
    const raw = fs.readFileSync(STATE_FILE, 'utf8');
    const j = JSON.parse(raw);
    S.items = Array.isArray(j.items) ? j.items : [];
    S.log = Array.isArray(j.log) ? j.log : [];
  } catch {
    S.items = [];
    S.log = [];
  }
  // 老数据兜底：补上缺的字段
  for (const it of S.items) {
    if (!it.id) it.id = newId();
    if (!it.kind) it.kind = 'once';
    if (it.enabled === undefined) it.enabled = true;
    if (it.nextAt === undefined) it.nextAt = calcNext(it);
  }
  S.loaded = true;
}

let saveTimer = null;
function saveState(now = false) {
  if (saveTimer && !now) return;
  const write = () => {
    saveTimer = null;
    try {
      fs.mkdirSync(path.dirname(STATE_FILE), { recursive: true });
      const body = JSON.stringify({ items: S.items, log: S.log.slice(0, cfg.logMax) }, null, 2);
      fs.writeFileSync(STATE_FILE + '.tmp', body);
      fs.renameSync(STATE_FILE + '.tmp', STATE_FILE);
    } catch (e) {
      console.error('[remind] 保存失败:', e && e.message);
    }
  };
  if (now) { write(); return; }
  saveTimer = setTimeout(write, 300);
  saveTimer.unref?.();
}

const newId = () => 'rm' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);

/* ───────────────────────── 时间 ───────────────────────── */

/**
 * 下一次该响的时间戳。
 *   once    —— 就是那个时刻（过了也返回它，好让页面显示「已过期」）
 *   daily   —— 今天这个点，过了就明天
 *   weekday —— 下一个周一到周五的这个点
 *   weekly  —— 下一个 wd 的这个点
 */
function calcNext(it, from = Date.now()) {
  if (it.kind === 'once') return it.at || null;
  const hh = clampInt(it.hh, 0, 23, 9);
  const mm = clampInt(it.mm, 0, 59, 0);
  if (it.kind === 'daily') {
    const t = new Date(from);
    t.setSeconds(0, 0); t.setHours(hh, mm, 0, 0);
    if (t.getTime() <= from) t.setDate(t.getDate() + 1);
    return t.getTime();
  }
  if (it.kind === 'weekday') {
    for (let i = 0; i < 8; i++) {
      const t = new Date(from);
      t.setDate(t.getDate() + i);
      t.setHours(hh, mm, 0, 0);
      const wd = t.getDay();
      if (wd === 0 || wd === 6) continue;
      if (t.getTime() <= from) continue;
      return t.getTime();
    }
    return null;
  }
  if (it.kind === 'weekly') {
    const wd = clampInt(it.wd, 0, 6, 1);
    for (let i = 0; i < 8; i++) {
      const t = new Date(from);
      t.setDate(t.getDate() + i);
      t.setHours(hh, mm, 0, 0);
      if (t.getDay() !== wd) continue;
      if (t.getTime() <= from) continue;
      return t.getTime();
    }
    return null;
  }
  return null;
}

const clampInt = (v, min, max, dflt) => {
  const n = Number(v);
  if (!Number.isFinite(n)) return dflt;
  return Math.min(max, Math.max(min, Math.round(n)));
};

/** 一句话描述重复规则 */
function kindText(it) {
  const hh = String(clampInt(it.hh, 0, 23, 9)).padStart(2, '0');
  const mm = String(clampInt(it.mm, 0, 59, 0)).padStart(2, '0');
  if (it.kind === 'once') return '一次性';
  if (it.kind === 'daily') return '每天 ' + hh + ':' + mm;
  if (it.kind === 'weekday') return '工作日 ' + hh + ':' + mm;
  if (it.kind === 'weekly') return '每' + WEEK_ZH[clampInt(it.wd, 0, 6, 1)] + ' ' + hh + ':' + mm;
  return '—';
}

/* ───────────────────────── 通知 ───────────────────────── */

/** AppleScript 字符串字面量：反斜杠和双引号都要转义 */
const q = (s) => '"' + String(s == null ? '' : s).replace(/\\/g, '\\\\').replace(/"/g, '\\"').replace(/\r?\n/g, ' ') + '"';

function notify(title, subtitle, message, sound) {
  const script = 'display notification ' + q(message)
    + ' with title ' + q(title)
    + (subtitle ? ' subtitle ' + q(subtitle) : '')
    + (sound === false ? '' : ' sound name "Ping"');
  return new Promise((resolve) => {
    execFile('osascript', ['-e', script], { timeout: 8000 }, (err, stdout, stderr) => {
      const ok = !err;
      S.lastNotify = {
        ok,
        at: Date.now(),
        message: ok ? '' : ((stderr && String(stderr).trim()) || (err && err.message) || '通知没发出去'),
      };
      resolve(ok);
    });
  });
}

/* ───────────────────────── 触发 ───────────────────────── */

let firing = false;

async function tick() {
  if (firing) return;
  firing = true;
  try {
    const now = Date.now();
    let dirty = false;
    for (const it of S.items) {
      if (!it.enabled) continue;
      let n = it.nextAt;
      if (!n) { n = calcNext(it, now); it.nextAt = n; dirty = true; }
      if (!n || n > now) continue;

      // 到点了。超过宽限期的记成错过，不补弹（除非它就是刚刚才该响）
      const late = now - n;
      if (late > cfg.graceMs) {
        it.missedAt = n;
        if (it.kind === 'once') {
          it.enabled = false;
          it.nextAt = null;
        } else {
          it.nextAt = calcNext(it, now + 1000);
        }
        dirty = true;
        continue;
      }

      await fire(it, n, late);
      dirty = true;
    }
    if (dirty) saveState();
  } finally {
    firing = false;
  }
}

async function fire(it, dueAt, lateMs) {
  const whenText = kindText(it);
  const extra = lateMs > 60000 ? '（晚了 ' + Math.round(lateMs / 60000) + ' 分钟）' : '';
  await notify('大肥猪 · 提醒', whenText, String(it.text || '该做事了') + extra);
  const at = Date.now();
  it.firedAt = at;
  it.fireCount = (it.fireCount || 0) + 1;
  S.log.unshift({ id: it.id, text: it.text, ts: at, kind: it.kind, late: lateMs > 60000 });
  S.log = S.log.slice(0, cfg.logMax);

  if (it.kind === 'once') {
    // 一次性的响过就停，留在列表里能看能删
    it.enabled = false;
    it.nextAt = null;
    it.doneAt = at;
  } else {
    it.nextAt = calcNext(it, at + 1000);
  }
  saveState(true);
}

/* ───────────────────────── 视图 ───────────────────────── */

function publicItem(it) {
  return {
    id: it.id,
    text: it.text,
    kind: it.kind,
    kindText: kindText(it),
    enabled: !!it.enabled,
    at: it.at || null,
    hh: it.hh, mm: it.mm, wd: it.wd,
    nextAt: it.enabled ? (it.nextAt || calcNext(it)) : null,
    firedAt: it.firedAt || null,
    doneAt: it.doneAt || null,
    createdAt: it.createdAt || null,
  };
}

function sortItems(list) {
  return list.slice().sort((a, b) => {
    const an = a.enabled ? (a.nextAt || Infinity) : Infinity;
    const bn = b.enabled ? (b.nextAt || Infinity) : Infinity;
    if (an !== bn) return an - bn;
    return (b.createdAt || 0) - (a.createdAt || 0);
  });
}

function nextOf() {
  const live = S.items.filter((x) => x.enabled && x.nextAt).sort((a, b) => a.nextAt - b.nextAt);
  return live[0] || null;
}

/** 今天还剩几条（按 nextAt 落在今天的算） */
function todayCount() {
  const start = new Date(); start.setHours(0, 0, 0, 0);
  const end = new Date(start); end.setDate(end.getDate() + 1);
  return S.items.filter((x) => x.enabled && x.nextAt && x.nextAt >= start.getTime() && x.nextAt < end.getTime()).length;
}

/* ───────────────────────── 路由 ───────────────────────── */

function json(ctx, code, obj) { return ctx.json(code, obj); }

async function readBody(ctx) {
  let b = {};
  try { b = await ctx.body(); } catch { return null; }
  return b && typeof b === 'object' ? b : null;
}

function cleanText(s) {
  return String(s == null ? '' : s).replace(/\s+/g, ' ').trim().slice(0, cfg.textMax);
}

export async function handle(ctx) {
  const p = ctx.p;

  if (p === '/api/remind/list') {
    const items = sortItems(S.items.map(publicItem));
    const nx = nextOf();
    return json(ctx, 200, {
      ok: true,
      now: Date.now(),
      items,
      log: S.log.slice(0, 20),
      next: nx ? { id: nx.id, text: nx.text, at: nx.nextAt, kindText: kindText(nx) } : null,
      todayCount: todayCount(),
      activeCount: S.items.filter((x) => x.enabled).length,
      notify: S.lastNotify,
      graceMs: cfg.graceMs,
    });
  }

  if (p === '/api/remind/add' && ctx.method === 'POST') {
    const b = await readBody(ctx);
    if (!b) return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' });
    const text = cleanText(b.text);
    if (!text) return json(ctx, 400, { ok: false, message: '提醒内容不能为空' });
    const kind = ['once', 'daily', 'weekday', 'weekly'].includes(b.kind) ? b.kind : 'once';

    const it = {
      id: newId(),
      text,
      kind,
      enabled: true,
      createdAt: Date.now(),
      firedAt: null,
      fireCount: 0,
    };

    if (kind === 'once') {
      const at = Number(b.at);
      if (!Number.isFinite(at) || at < Date.now() - 60000) {
        return json(ctx, 400, { ok: false, message: '时间要选在将来' });
      }
      it.at = Math.round(at);
      it.nextAt = it.at;
    } else {
      it.hh = clampInt(b.hh, 0, 23, 9);
      it.mm = clampInt(b.mm, 0, 59, 0);
      if (kind === 'weekly') it.wd = clampInt(b.wd, 0, 6, 1);
      it.nextAt = calcNext(it);
      if (!it.nextAt) return json(ctx, 400, { ok: false, message: '这个重复规则算不出下一次时间' });
    }

    S.items.push(it);
    saveState(true);
    return json(ctx, 200, { ok: true, item: publicItem(it) });
  }

  if (p === '/api/remind/update' && ctx.method === 'POST') {
    const b = await readBody(ctx);
    if (!b) return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' });
    const it = S.items.find((x) => x.id === b.id);
    if (!it) return json(ctx, 404, { ok: false, message: '没有这条提醒' });
    const patch = b.patch || {};

    if ('enabled' in patch) {
      it.enabled = !!patch.enabled;
      if (it.enabled) {
        if (it.kind === 'once') {
          // 重新打开一个已经响过的一次性提醒：时间已过就没意义，要求改时间
          if (!it.at || it.at <= Date.now()) {
            return json(ctx, 400, { ok: false, message: '这条的时间已经过了，改个时间再打开' });
          }
          it.nextAt = it.at;
        } else {
          it.nextAt = calcNext(it);
        }
        delete it.doneAt;
      } else {
        it.nextAt = null;
      }
    }
    if (typeof patch.text === 'string') {
      const t = cleanText(patch.text);
      if (!t) return json(ctx, 400, { ok: false, message: '提醒内容不能为空' });
      it.text = t;
    }
    if (typeof patch.kind === 'string' && ['once', 'daily', 'weekday', 'weekly'].includes(patch.kind)) {
      it.kind = patch.kind;
    }
    if ('at' in patch) {
      const at = Number(patch.at);
      if (Number.isFinite(at)) { it.at = Math.round(at); it.kind = 'once'; }
    }
    if ('hh' in patch) it.hh = clampInt(patch.hh, 0, 23, it.hh ?? 9);
    if ('mm' in patch) it.mm = clampInt(patch.mm, 0, 59, it.mm ?? 0);
    if ('wd' in patch) it.wd = clampInt(patch.wd, 0, 6, it.wd ?? 1);
    if (it.enabled) it.nextAt = calcNext(it);

    saveState(true);
    return json(ctx, 200, { ok: true, item: publicItem(it) });
  }

  if (p === '/api/remind/done' && ctx.method === 'POST') {
    const b = await readBody(ctx);
    if (!b) return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' });
    const it = S.items.find((x) => x.id === b.id);
    if (!it) return json(ctx, 404, { ok: false, message: '没有这条提醒' });
    it.enabled = false;
    it.nextAt = null;
    it.doneAt = Date.now();
    saveState(true);
    return json(ctx, 200, { ok: true, item: publicItem(it) });
  }

  if (p === '/api/remind/snooze' && ctx.method === 'POST') {
    const b = await readBody(ctx);
    if (!b) return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' });
    const it = S.items.find((x) => x.id === b.id);
    if (!it) return json(ctx, 404, { ok: false, message: '没有这条提醒' });
    const minutes = clampInt(b.minutes, 1, 24 * 60, cfg.snoozeMin);
    const at = Date.now() + minutes * 60 * 1000;
    // 延后不改原规则：一次性提醒直接改时间，重复的临时插一条一次性的
    if (it.kind === 'once') {
      it.at = at;
      it.nextAt = at;
      it.enabled = true;
      delete it.doneAt;
    } else {
      S.items.push({
        id: newId(), text: it.text, kind: 'once', at, nextAt: at,
        enabled: true, createdAt: Date.now(), snoozedFrom: it.id,
      });
    }
    saveState(true);
    return json(ctx, 200, { ok: true, at, minutes });
  }

  if (p === '/api/remind/del' && ctx.method === 'POST') {
    const b = await readBody(ctx);
    if (!b) return json(ctx, 400, { ok: false, message: '请求体不是合法 JSON' });
    const before = S.items.length;
    S.items = S.items.filter((x) => x.id !== b.id);
    if (S.items.length === before) return json(ctx, 404, { ok: false, message: '没有这条提醒' });
    saveState(true);
    return json(ctx, 200, { ok: true });
  }

  if (p === '/api/remind/log/clear' && ctx.method === 'POST') {
    S.log = [];
    saveState(true);
    return json(ctx, 200, { ok: true });
  }

  if (p === '/api/remind/test' && ctx.method === 'POST') {
    const ok = await notify('大肥猪 · 提醒', '测试通知', '看到这条，说明到点能弹出来。');
    return json(ctx, 200, {
      ok,
      notify: S.lastNotify,
      message: ok ? '已经发出去了' : ('没发出去：' + (S.lastNotify.message || '未知原因')),
    });
  }

  return false;
}

export async function summary() {
  const nx = nextOf();
  const now = Date.now();
  return {
    ready: true,
    path: '/remind/',
    count: S.items.filter((x) => x.enabled).length,
    todayCount: todayCount(),
    nextAt: nx ? nx.nextAt : null,
    nextInMs: nx ? Math.max(0, nx.nextAt - now) : null,
    nextText: nx ? String(nx.text).slice(0, 40) : '',
    notifyOk: S.lastNotify.ok === null ? null : !!S.lastNotify.ok,
  };
}

export async function init() {
  loadState();
  void tick();
  S.timer = setInterval(() => { void tick(); }, cfg.tickMs);
  S.timer.unref?.();
}
