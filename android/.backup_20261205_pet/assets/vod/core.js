/**
 * 请看 · 核心逻辑（平台无关）
 *
 * Node 服务与 Cloudflare Worker 共用同一份。
 * 只做纯数据变换：采集站 JSON → 统一条目；share 短链 → 真 m3u8；m3u8 → 本地代理地址。
 * 不发请求、不碰文件系统 —— fetch 由调用方注入。
 *
 * 设计来源：
 *   网飞猫 com.salmon.film    —— vod_play_from / vod_play_url 三分隔符结构、
 *                                 share 页里 `const url = "/xxx/index.m3u8?sign=.."`
 *   闪剧   com.qwtt.taiyuewc  —— 端点池优先级与回退、URI= 重写（含 EXT-X-KEY）、
 *                                 Range 透传、CORS 暴露 Content-Range
 */

// ── HTML 实体（采集站常见双重转义 &amp;nbsp;）─────────────────
const ENT = {
  amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ',
  ldquo: '\u201c', rdquo: '\u201d', lsquo: '\u2018', rsquo: '\u2019',
  hellip: '\u2026', mdash: '\u2014', ndash: '\u2013', middot: '\u00b7',
  emsp: '\u2003', ensp: '\u2002', thinsp: '\u2009',
};

function decodeOnce(s) {
  return String(s)
    .replace(/<br\s*\/?>/gi, '\n')
    .replace(/<\/?(p|div|li|tr)[^>]*>/gi, '\n')
    .replace(/<[^>]+>/g, '')
    .replace(/&(#x?[0-9a-f]+|[a-z]+);/gi, (m, e) => {
      if (e[0] === '#') {
        const cp = e[1].toLowerCase() === 'x' ? parseInt(e.slice(2), 16) : parseInt(e.slice(1), 10);
        return Number.isFinite(cp) && cp > 0 && cp < 0x110000 ? String.fromCodePoint(cp) : '';
      }
      const k = e.toLowerCase();
      return k in ENT ? ENT[k] : '';
    })
    .replace(/[ \t\u00a0]+/g, ' ')
    .replace(/\n[ \t]+/g, '\n')
    .replace(/\n{3,}/g, '\n\n')
    .trim();
}

function cleanHtml(s) {
  if (!s) return '';
  let t = String(s);
  for (let i = 0; i < 2; i++) {
    const n = decodeOnce(t);
    if (n === t) break;
    t = n;
  }
  return t;
}

// ── base64url ────────────────────────────────────────────────
// base64url：Node 与 Cloudflare Workers 通用（不依赖 Buffer）
const _enc = new TextEncoder();
const _dec = new TextDecoder();

function b64u(s) {
  const bytes = _enc.encode(String(s));
  let bin = '';
  for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
  return btoa(bin).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function unb64u(s) {
  let t = String(s).replace(/-/g, '+').replace(/_/g, '/');
  while (t.length % 4) t += '=';
  const bin = atob(t);
  const bytes = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) bytes[i] = bin.charCodeAt(i);
  return _dec.decode(bytes);
}

// ── 采集站接口结构（苹果 CMS v10）─────────────────────────────

/** vod_play_from / vod_play_url → [{flag, episodes:[{name,url}]}] */
function parsePlaySources(from, urlStr) {
  if (!from || !urlStr) return [];
  const froms = String(from).split('$$$');
  const groups = String(urlStr).split('$$$');
  const out = [];
  for (let i = 0; i < froms.length; i++) {
    const raw = groups[i] || '';
    const eps = [];
    for (const item of raw.split('#')) {
      const s = item.trim();
      if (!s) continue;
      const p = s.indexOf('$');
      const name = p >= 0 ? s.slice(0, p) : s;
      const url = p >= 0 ? s.slice(p + 1) : '';
      if (!url || !/^https?:\/\//i.test(url.trim())) continue;
      eps.push({ name: name.trim() || ('第' + (eps.length + 1) + '集'), url: url.trim() });
    }
    if (eps.length) out.push({ flag: froms[i].trim() || ('线路' + (out.length + 1)), episodes: eps });
  }
  return out;
}

const NOISE = /[\s\[\]【】()（）《》·\-_:：!！?？,，。.]/g;

/** 相关度：5 完全同名 / 4 去后缀同名 / 3 前缀 / 2 包含 / 1 其它 */
function relevance(name, kw) {
  const n = String(name || '').replace(NOISE, '');
  const k = String(kw || '').replace(NOISE, '');
  if (!n || !k) return 1;
  if (n === k) return 5;
  const stripped = n.replace(/(普通话版|粤语版|国语版|电影解说|预告片|花絮|合集|全集|正片|抢先版|TC|HD|BD)$/i, '');
  if (stripped === k) return 4;
  if (n.startsWith(k)) return 3;
  if (n.includes(k)) return 2;
  return 1;
}

/** 单条采集站记录 → 统一条目 */
function normItem(v, ep) {
  return {
    source: ep.id,
    sourceName: ep.name,
    id: String(v.vod_id),
    name: v.vod_name || '',
    sub: v.vod_sub || '',
    remarks: v.vod_remarks || '',
    year: v.vod_year || '',
    area: v.vod_area || '',
    type: v.type_name || '',
    klass: v.vod_class || '',
    pic: v.vod_pic || '',
    actor: v.vod_actor || '',
    director: v.vod_director || '',
    score: v.vod_score || '',
    lang: v.vod_lang || '',
    updatedAt: v.vod_time || '',
    blurb: cleanHtml(v.vod_blurb || v.vod_content || ''),
    playFrom: v.vod_play_from || '',
    playUrl: v.vod_play_url || '',
  };
}

/** 同名聚合 + 相关度排序（网飞猫「一次搜索看全站」）*/
function mergeAndRank(items, kw) {
  const merged = new Map();
  for (const it of items) {
    // 同名同年算同一条，但不同源的"集数"常常不同，所以按 名称|年份|remarks 细分
    const key = it.name + '|' + it.year;
    const head = {
      source: it.source,
      sources: [{
        source: it.source,
        sourceName: it.sourceName,
        id: it.id,
        remarks: it.remarks,
      }],
    };
    if (!merged.has(key)) {
      merged.set(key, Object.assign({}, it, head, { rel: relevance(it.name, kw) }));
    } else {
      merged.get(key).sources.push({
        source: it.source,
        sourceName: it.sourceName,
        id: it.id,
        remarks: it.remarks,
      });
    }
  }

  const list = [...merged.values()];
  list.sort((a, b) => {
    if (b.rel !== a.rel) return b.rel - a.rel;
    if (b.sources.length !== a.sources.length) return b.sources.length - a.sources.length;
    return String(b.updatedAt || '').localeCompare(String(a.updatedAt || ''));
  });
  return list;
}

// ── share 短链展开（网飞猫链路）─────────────────────────────────
const SHARE_RE = /\/(?:share|play|vodplay|py|v_show|vod)\//i;

const SHARE_PATTERNS = [
  /const\s+url\s*=\s*["']([^"']+)["']/,
  /var\s+url\s*=\s*["']([^"']+)["']/,
  /let\s+url\s*=\s*["']([^"']+)["']/,
  /"url"\s*:\s*"([^"]+)"/,
  /['"](?:url|src|source)\s*:\s*["']([^"']+\.m3u8[^"']*)["']/,
  /["'](https?:\/\/[^"']+?\.m3u8[^"']*)["']/,
  /["'](\/[^"']+?\.m3u8[^"']*)["']/,
];

function absolutize(u, base) {
  if (/^https?:\/\//i.test(u)) return u;
  if (u.startsWith('//')) return 'https:' + u;
  try { return new URL(u, base).toString(); } catch { return u; }
}

/** 静态判断：是否明显是直链，可免掉探查 */
function looksDirect(u) {
  return /\.(m3u8|mp4|flv|mkv|avi|m4v|mov|ts)(\?|$)/i.test(String(u || ''));
}

function looksShare(u) {
  return SHARE_RE.test(String(u || ''));
}

/** 从 share 页 HTML 里挖真地址 */
function extractMediaUrl(html) {
  for (const re of SHARE_PATTERNS) {
    const m = html.match(re);
    if (m) {
      const u = m[1];
      if (/\.(m3u8|mp4)/i.test(u)) return u;
    }
  }
  const any = html.match(/https?:\/\/[^"'\s<>]+?\.(m3u8|mp4)[^"'\s<>]*/);
  if (any) return any[0];
  return null;
}

// ── HLS 播放列表重写 ─────────────────────────────────────────── sensation

/** 是否 m3u8 文本 */
function isPlaylist(buf) {
  if (!buf) return false;
  // Uint8Array（Worker）与 Buffer（Node）都支持，避免依赖 toString('utf8')
  const n = Math.min(32, buf.length);
  let head = '';
  for (let i = 0; i < n; i++) head += String.fromCharCode(buf[i]);
  return head.trimStart().startsWith('#EXTM3U');
}

/**
 * 把 m3u8 里所有地址换成本地代理。
 * 分片与子播放列表 → /proxy?u=
 * EXT-X-KEY 的 URI、EXT-X-MAP、EXT-X-MEDIA 同理（关键：不换 key 就解不开）
 */
function rewritePlaylist(text, baseUrl, proxyPath) {
  const base = new URL(baseUrl);
  const pp = proxyPath || '/proxy';
  const out = [];
  for (const line of String(text).split(/\r?\n/)) {
    const t = line.trim();
    if (!t) { out.push(line); continue; }

    if (t.startsWith('#')) {
      out.push(t.replace(/URI="([^"]+)"/g, (m, u) => {
        const abs = absolutize(u, base);
        return 'URI="' + pp + '?u=' + b64u(abs) + '"';
      }));
      continue;
    }
    out.push(pp + '?u=' + b64u(absolutize(t, base)));
  }
  return out.join('\n');
}

/** 播放地址 → 代理地址 */
function proxyUrlFor(u, proxyPath) {
  return (proxyPath || '/proxy') + '?u=' + b64u(u);
}

// ── 端点池排序（闪剧 endpoints/priority 语义）────────────────────
const HEALTH = { TRIP_FAILS: 2, COOLDOWN_MS: 60000, EWMA: 0.35 };

function noteOk(ep, ms) {
  ep.ok = (ep.ok || 0) + 1;
  ep.streakFail = 0;
  ep.lastError = null;
  ep.ms = ms;
  ep.msEwma = ep.msEwma == null ? ms : ep.msEwma * (1 - HEALTH.EWMA) + ms * HEALTH.EWMA;
  return ep;
}

function noteFail(ep, errDesc) {
  ep.fail = (ep.fail || 0) + 1;
  ep.streakFail = (ep.streakFail || 0) + 1;
  ep.lastError = String(errDesc);
  if (ep.streakFail >= HEALTH.TRIP_FAILS) {
    ep.cooldownUntil = Date.now() + HEALTH.COOLDOWN_MS;
    ep.streakFail = 0;
  }
  return ep;
}

/** 未冷却 → priority 小 → 成功率 高 → 均速快 */
function rankEndpoints(list, now) {
  const t = now || Date.now();
  return list.filter(e => e.enabled !== false).slice().sort((a, b) => {
    const ac = (a.cooldownUntil || 0) > t ? 1 : 0;
    const bc = (b.cooldownUntil || 0) > t ? 1 : 0;
    if (ac !== bc) return ac - bc;
    const ap = a.priority == null ? 100 : a.priority;
    const bp = b.priority == null ? 100 : b.priority;
    if (ap !== bp) return ap - bp;
    const at = (a.ok || 0) + (a.fail || 0);
    const bt = (b.ok || 0) + (b.fail || 0);
    const ar = at ? a.ok / at : 0.5;
    const br = bt ? b.ok / bt : 0.5;
    if (Math.abs(ar - br) > 0.05) return br - ar;
    if (a.msEwma != null && b.msEwma != null) return a.msEwma - b.msEwma;
    return (b.weight || 1) - (a.weight || 1);
  });
}
