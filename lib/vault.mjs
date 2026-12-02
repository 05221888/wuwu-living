/**
 * 密码房间 —— 输入密码才能看地区信息 html
 *
 * 安全模型（本地可信、防误开，不是防入侵）：
 *   · 密码 scrypt 哈希存 config/vault.json（salt 随机），绝不存明文；
 *   · 校验用 timingSafeEqual，避免按字节比较泄漏；
 *   · 解锁后发一个随机 session token，存 httpOnly cookie（SameSite=Lax）；
 *     token 只在内存里（Map），客厅一重启全部失效 → 重新输入密码；
 *   · 未认证访问 /vault/doc/... 一律 403，连文件名都不回显；
 *   · 只服务 config 里白名单列的两个绝对路径，杜绝路径穿越 / 任意文件读。
 *
 * 接口：
 *   GET  /vault/                    房间页（登录页 / 内容页，服务端不管，前端判）
 *   GET  /api/vault/state           { locked, docs:[{id,name}] }   ← locked 也只回名字
 *   POST /api/vault/unlock          { password } → 成功 set-cookie + { ok, docs, expiresAt }
 *   POST /api/vault/lock            清 cookie + 销毁 token（对称：有进必有出）
 *   POST /api/vault/passwd          { oldPassword, newPassword } → 改密（须已解锁+旧密码正确），改完清所有会话
 *   GET  /api/vault/doc/<id>        认证后流式返回 html（支持 Range）
 *
 * 回滚：删本文件 + rooms.mjs ROOM_LIST 去掉 vault 行 + 还原 *.bak-vault-*。
 */
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { fileURLToPath } from 'node:url';
import { sendPrepared } from './http_compress.mjs';
import { sendFile } from './http_file.mjs';

export const meta = { id: 'vault', name: '密码房间', color: '#B07FD6' };

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const CONFIG = path.join(ROOT, 'config', 'vault.json');
const COOKIE = 'vault_sid';

function loadCfg() {
  try { return JSON.parse(fs.readFileSync(CONFIG, 'utf8')); }
  catch (e) { return { salt: '', passwordHash: '', docs: [], sessionTtlMs: 86400000 }; }
}

/** session token → 过期时间；只在内存，重启即锁 */
const sessions = new Map();
const TTL = () => Number(loadCfg().sessionTtlMs) || 86400000;
function newSession() {
  const tok = crypto.randomBytes(32).toString('hex');
  sessions.set(tok, Date.now() + TTL());
  // 顺手清过期
  for (const [k, v] of sessions) if (v <= Date.now()) sessions.delete(k);
  return tok;
}
function cookieValue(req) {
  const raw = req.headers && req.headers.cookie;
  if (!raw) return '';
  for (const part of raw.split(';')) {
    const i = part.indexOf('=');
    if (i < 0) continue;
    if (part.slice(0, i).trim() === COOKIE) return part.slice(i + 1).trim();
  }
  return '';
}
function authed(req) {
  const tok = cookieValue(req);
  if (!tok) return false;
  const exp = sessions.get(tok);
  if (!exp) return false;
  if (exp <= Date.now()) { sessions.delete(tok); return false; }
  return true;
}

function checkPassword(pw) {
  const cfg = loadCfg();
  if (!cfg.salt || !cfg.passwordHash) return false;
  const a = Buffer.from(cfg.passwordHash, 'hex');
  const b = crypto.scryptSync(String(pw), Buffer.from(cfg.salt, 'hex'), a.length);
  return a.length === b.length && crypto.timingSafeEqual(a, b);
}

function setCookie(res, tok, maxAgeSec) {
  res.setHeader('set-cookie', `${COOKIE}=${tok}; Path=/; HttpOnly; SameSite=Lax; Max-Age=${maxAgeSec}`);
}
function clearCookie(res) {
  res.setHeader('set-cookie', `${COOKIE}=; Path=/; HttpOnly; SameSite=Lax; Max-Age=0`);
}

function sendJson(ctx, code, obj) {
  return ctx.json(code, obj);
}

function docById(id) {
  const cfg = loadCfg();
  const d = (cfg.docs || []).find((x) => x && x.id === id);
  if (!d || !d.path) return null;
  // 白名单绝对路径 + 必须存在，杜绝穿越
  if (!path.isAbsolute(d.path) || !fs.existsSync(d.path)) return null;
  return d;
}

export async function handle(ctx) {
  const p = ctx.p;

  if (p === '/api/vault/state') {
    const cfg = loadCfg();
    return sendJson(ctx, 200, {
      ok: true,
      locked: !authed(ctx.req),
      docs: (cfg.docs || []).map((d) => ({ id: d.id, name: d.name })),
    });
  }

  if (p === '/api/vault/unlock' && ctx.method === 'POST') {
    let body;
    try { body = await ctx.body(); } catch { return sendJson(ctx, 400, { ok: false, error: '请求体不是合法 JSON' }); }
    const pw = body && body.password;
    if (typeof pw !== 'string' || !pw) return sendJson(ctx, 400, { ok: false, error: '请输入密码' });
    if (!checkPassword(pw)) return sendJson(ctx, 401, { ok: false, error: '密码不对' });
    const tok = newSession();
    const sec = Math.floor(TTL() / 1000);
    setCookie(ctx.res, tok, sec);
    const cfg = loadCfg();
    return sendJson(ctx, 200, {
      ok: true,
      expiresAt: Date.now() + TTL(),
      docs: (cfg.docs || []).map((d) => ({ id: d.id, name: d.name })),
    });
  }

  // 自包含数据：直接把地区信息记录解码成 JSON 返回（认证后），不再依赖 :8899 的 CORS
  if (p === '/api/vault/data') {
    if (!authed(ctx.req)) return sendJson(ctx, 403, { ok: false, error: '未解锁' });
    // 数据从配置的 dataFile 读；取 HTML 里 atob(base64) 内嵌的那份
    const cfg = loadCfg();
    const htmlFile = (cfg.docs || []).find((d) => d && d.id === 'table');
    if (!htmlFile || !fs.existsSync(htmlFile.path)) return sendJson(ctx, 404, { ok: false, error: '数据文件不存在' });
    try {
      const html = fs.readFileSync(htmlFile.path, 'utf8');
      const m = html.match(/atob\(["']([^"']+)["']\)/);
      if (!m) return sendJson(ctx, 500, { ok: false, error: '数据格式不认识' });
      const decoded = JSON.parse(Buffer.from(m[1], 'base64').toString('utf8'));
      // 内嵌数据可能是 {data,prov,city} 结构，也可能直接是数组，统一取记录数组
      const records = Array.isArray(decoded) ? decoded : (Array.isArray(decoded.data) ? decoded.data : []);
      return sendJson(ctx, 200, { ok: true, total: records.length, records });
    } catch (e) {
      return sendJson(ctx, 500, { ok: false, error: '数据解码失败：' + (e && e.message ? e.message : e) });
    }
  }

  // 图片：只从配置的 photoDir 白名单目录读，文件名严格校验，杜绝穿越
  if (p.startsWith('/api/vault/photo/')) {
    if (!authed(ctx.req)) return sendJson(ctx, 403, { ok: false, error: '未解锁' });
    const name = decodeURIComponent(p.slice('/api/vault/photo/'.length));
    if (!/^[A-Za-z0-9_.-]+\.(jpg|jpeg|png|webp|gif)$/i.test(name)) {
      return sendJson(ctx, 400, { ok: false, error: '图片名不合法' });
    }
    const cfg = loadCfg();
    const photoDir = cfg.photoDir;
    if (!photoDir || !path.isAbsolute(photoDir)) return sendJson(ctx, 404, { ok: false, error: '没配图片目录' });
    const abs = path.join(photoDir, name);
    if (!abs.startsWith(photoDir + path.sep) || !fs.existsSync(abs)) return sendJson(ctx, 404, { ok: false, error: '没有这张图' });
    const ext = path.extname(abs).toLowerCase();
    const type = ext === '.png' ? 'image/png' : ext === '.webp' ? 'image/webp' : ext === '.gif' ? 'image/gif' : 'image/jpeg';
    await sendFile(ctx.req, ctx.res, abs, {
      mimeOf: () => type,
      sendJson: (res, code, obj) => res.writeHead(code, { 'content-type': 'application/json' }).end(JSON.stringify(obj)),
      headers: { 'cache-control': 'private, max-age=3600' },
    });
    return true;
  }

  if (p === '/api/vault/lock' && ctx.method === 'POST') {
    const tok = cookieValue(ctx.req);
    if (tok) sessions.delete(tok);
    clearCookie(ctx.res);
    return sendJson(ctx, 200, { ok: true });
  }

  // 改密码：必须已解锁，且旧密码正确。改完清掉所有会话（含自己）→ 前端跳回登录页重输。
  if (p === '/api/vault/passwd' && ctx.method === 'POST') {
    if (!authed(ctx.req)) return sendJson(ctx, 403, { ok: false, error: '未解锁' });
    let body;
    try { body = await ctx.body(); } catch { return sendJson(ctx, 400, { ok: false, error: '请求体不是合法 JSON' }); }
    const oldPw = body && body.oldPassword;
    const newPw = body && body.newPassword;
    if (typeof oldPw !== 'string' || !oldPw) return sendJson(ctx, 400, { ok: false, error: '请输入当前密码' });
    if (typeof newPw !== 'string' || newPw.length < 4) return sendJson(ctx, 400, { ok: false, error: '新密码至少 4 位' });
    if (!checkPassword(oldPw)) return sendJson(ctx, 401, { ok: false, error: '当前密码不对' });
    // 原子备份 + 写回
    const cfg = loadCfg();
    try {
      const bak = CONFIG + '.bak-' + new Date().toISOString().replace(/[:.]/g, '-');
      fs.copyFileSync(CONFIG, bak);
      const salt = crypto.randomBytes(16).toString('hex');
      cfg.salt = salt;
      cfg.passwordHash = crypto.scryptSync(newPw, Buffer.from(salt, 'hex'), 32).toString('hex');
      fs.writeFileSync(CONFIG, JSON.stringify(cfg, null, 2) + '\n');
    } catch (e) {
      return sendJson(ctx, 500, { ok: false, error: '写配置失败：' + (e && e.message ? e.message : e) });
    }
    // 改密后所有旧会话作废
    sessions.clear();
    clearCookie(ctx.res);
    return sendJson(ctx, 200, { ok: true });
  }

  if (p.startsWith('/api/vault/doc/')) {
    if (!authed(ctx.req)) return sendJson(ctx, 403, { ok: false, error: '未解锁' });
    const id = decodeURIComponent(p.slice('/api/vault/doc/'.length));
    const d = docById(id);
    if (!d) return sendJson(ctx, 404, { ok: false, error: '没有这份文档' });
    await sendFile(ctx.req, ctx.res, d.path, {
      mimeOf: (f) => (String(f).toLowerCase().endsWith('.html') ? 'text/html; charset=utf-8' : 'application/octet-stream'),
      sendJson: (res, code, obj) => res.writeHead(code, { 'content-type': 'application/json' }).end(JSON.stringify(obj)),
      headers: { 'cache-control': 'private, no-store', 'content-security-policy': "default-src 'self' data: blob:; img-src 'self' data: blob: https:; style-src 'self' 'unsafe-inline'; script-src 'self' 'unsafe-inline' blob:" },
    });
    return true;
  }

  return false;
}

export async function summary() {
  return { ready: true, path: '/vault/', locked: true }; // 首页不暴露任何解锁态细节
}
