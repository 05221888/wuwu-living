/**
 * 解万（jiexiwanwu.cn）—— 视频解析房间
 *
 * 逆向契约（2026-11-28 实测）：
 *   POST https://jiexiwanwu.cn/api/parse
 *     body  = { "text": "<分享链接>" }   （必须是 JSON；form 编码会回首页）
 *     ok    = { site, title, type, author, description, cover, coverDownload,
 *               streams:[{ quality, ext, size, previewUrl, downloadUrl, audioDownloadUrl? }] }
 *     fail  = { error }  HTTP 400
 *   视频流有两种：直链 https://...（浏览器直连即可）与 /api/file?t=<JWT>、/api/merge?t=<JWT>。
 *   /api/file 实测支持 Range（206 + content-range），可作播放器源；/api/merge 是音视频合并下载。
 *
 * 本房间不重造解析算法，只做三件事：
 *   1. 服务端代转发 /api/parse（避浏览器 CORS），并把上游错误如实回传；
 *   2. 把 /api/file|/api/merge 的 t= token 代理到解万，绝不代理任意 URL（防开放代理）；
 *   3. 自己不做任何站内抓取、不碰主页、只解析用户主动粘贴的单条公开分享链接。
 *
 * 接口：
 *   GET  /api/jiexi/state        配置/支持平台/后端连通
 *   POST /api/jiexi/parse        { text } -> 解析结果
 *   GET  /api/jiexi/file?t=...   -> 307 到解万 /api/file?t=...（仅白名单路径 + 签名 token）
 *   GET  /api/jiexi/merge?t=...  -> 同上
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { roomConfig } from './rooms.mjs';

export const meta = { id: 'jiexi', name: '视频解析', color: '#6FBFB4' };

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const DEFAULTS = {
  base: 'https://jiexiwanwu.cn',
  timeoutMs: 30000,
  platforms: [
    '哔哩哔哩（含会员清晰度）', '抖音', '快手', '小红书', '微信视频号',
    '微博', '西瓜视频', 'TikTok', 'YouTube', 'B站合集/分P',
  ],
};
const cfg = Object.assign({}, DEFAULTS, roomConfig('jiexi', DEFAULTS));

/** 规范化 base：去尾部斜杠；只接受 https 域名，防止配置注入成内网地址 */
function baseUrl() {
  try {
    const u = new URL(String(cfg.base || DEFAULTS.base));
    if (u.protocol !== 'https:') return DEFAULTS.base;
    return u.origin;
  } catch {
    return DEFAULTS.base;
  }
}

function json(ctx, code, obj) {
  return ctx.json(code, obj);
}

/** 上游返回的 /api/file?t=… 是相对路径，浏览器会当成客厅地址而 404；改写成解万绝对地址 */
function abs(u) {
  const s = String(u || '');
  if (s.startsWith('/api/file?') || s.startsWith('/api/merge?')) return baseUrl() + s;
  return s;
}

/** 服务端转发 parse。CORS 由客厅同源自带，前端只打 /api/jiexi/parse */
async function parseLink(text) {
  const ctrl = new AbortController();
  const timer = setTimeout(() => ctrl.abort(), Number(cfg.timeoutMs) || 30000);
  try {
    const resp = await fetch(baseUrl() + '/api/parse', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
      body: JSON.stringify({ text }),
      signal: ctrl.signal,
    });
    let payload;
    try { payload = await resp.json(); } catch { payload = null; }
    if (!resp.ok) {
      return { ok: false, status: resp.status, error: (payload && payload.error) || `解析服务返回 ${resp.status}` };
    }
    if (!payload || typeof payload !== 'object') {
      return { ok: false, status: 502, error: '解析服务返回了无法识别的数据' };
    }
    // 只透传已知字段，避免上游多塞的东西原样落到页面
    const clean = {
      site: String(payload.site || ''),
      title: String(payload.title || ''),
      type: String(payload.type || ''),
      author: String(payload.author || ''),
      description: String(payload.description || ''),
      cover: String(payload.cover || ''),
      coverDownload: abs(payload.coverDownload),
      streams: Array.isArray(payload.streams) ? payload.streams.map((s) => ({
        quality: String(s.quality || ''),
        ext: String(s.ext || ''),
        size: Number(s.size) || 0,
        previewUrl: abs(s.previewUrl),
        downloadUrl: abs(s.downloadUrl),
        audioDownloadUrl: s.audioDownloadUrl ? abs(s.audioDownloadUrl) : '',
      })) : [],
    };
    return { ok: true, status: 200, data: clean };
  } catch (e) {
    const aborted = e && e.name === 'AbortError';
    return { ok: false, status: 504, error: aborted ? '解析超时，请稍后重试' : `连接解析服务失败：${e && e.message ? e.message : e}` };
  } finally {
    clearTimeout(timer);
  }
}

/** 只代理解万自己的签名文件端点；t= 是 JWT，不含 :// 与 ..，杜绝开放代理 */
function redirectFile(ctx, kind) {
  const t = ctx.query.get('t') || '';
  if (!t || !/^[A-Za-z0-9._~-]+$/.test(t)) {
    return ctx.json(400, { ok: false, error: '文件令牌不合法' });
  }
  const target = `${baseUrl()}/api/${kind}?t=${encodeURIComponent(t)}`;
  ctx.res.writeHead(307, {
    location: target,
    'cache-control': 'no-store',
    'access-control-allow-origin': '*',
  });
  return ctx.res.end();
}

export async function handle(ctx) {
  const p = ctx.p;
  if (p === '/api/jiexi/state') {
    return json(ctx, 200, {
      ok: true,
      backend: baseUrl(),
      platforms: cfg.platforms,
      note: '只解析你粘贴的单条公开分享链接，不抓取主页；版权归原作者。',
    });
  }
  if (p === '/api/jiexi/parse' && ctx.method === 'POST') {
    let body;
    try { body = await ctx.body(); } catch (e) {
      return json(ctx, 400, { ok: false, error: '请求体不是合法 JSON' });
    }
    const text = String((body && body.text) || '').trim();
    if (!text) return json(ctx, 400, { ok: false, error: '请先粘贴分享链接' });
    if (text.length > 4000) return json(ctx, 400, { ok: false, error: '链接太长了（上限 4000 字）' });
    const r = await parseLink(text);
    if (!r.ok) return json(ctx, r.status, { ok: false, error: r.error });
    return json(ctx, 200, Object.assign({ ok: true }, r.data));
  }
  if (p === '/api/jiexi/file') return redirectFile(ctx, 'file');
  if (p === '/api/jiexi/merge') return redirectFile(ctx, 'merge');
  return false;
}

export async function summary() {
  return {
    ready: true,
    path: '/jiexi/',
    platforms: cfg.platforms.length,
    backend: baseUrl(),
  };
}
