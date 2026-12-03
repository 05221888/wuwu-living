/**
 * 技能库 —— 把这台电脑上装着的 SKILL.md 摊开看。
 *
 * 就一件事：~/.agents/skills 下每个目录都是一门手艺，名字、一句话说明、版本、改过没改过。
 * 只读：不启用、不关闭、不改文件。技能是 DSH 在用的东西，客厅不该有权限动它。
 */
import fs from 'node:fs/promises';
import path from 'node:path';
import os from 'node:os';

export const meta = { id: 'skills', name: '技能库', color: '#A79BC9' };

const ROOT = path.join(os.homedir(), '.agents', 'skills');
const MAX_DESC = 260;
const MAX_FILE = 512 * 1024;
const TEXT_EXT = new Set(['.md', '.txt', '.json', '.yml', '.yaml', '.js', '.mjs', '.cjs', '.py', '.sh', '.csv', '.tsv', '.toml', '.html', '.css']);

let CACHE = { at: 0, items: [], byKey: new Map() };
const TTL = 20000;

/** 启动时先把名单扫一遍：346 个目录第一次读约 0.8s，别让首页第一屏等它 */
export async function init() {
  try { await scan(); } catch {}
}

/* ── frontmatter：只认第一段 --- 之间，够用就行 ── */
function parseFront(text) {
  const m = text.match(/^---\r?\n([\s\S]*?)\r?\n---/);
  if (!m) return {};
  const top = {};
  const nested = {};
  let cur = null;
  let bucket = top;
  for (const raw of m[1].split(/\r?\n/)) {
    if (!raw.trim()) continue;
    const indented = /^\s+/.test(raw);
    const kv = raw.match(/^\s*([A-Za-z_][\w-]*):\s*(.*)$/);
    if (kv) {
      const key = kv[1];
      const val = kv[2];
      if (indented) { cur = key; bucket = nested; } else { cur = key; bucket = top; }
      bucket[key] = val;
    } else if (cur && indented) {
      bucket[cur] = String(bucket[cur] || '') + ' ' + raw.trim();
    }
  }
  return { ...top, ...nested };
}

function clean(s) {
  if (s == null) return '';
  let v = String(s).trim();
  if ((v.startsWith('"') && v.endsWith('"')) || (v.startsWith("'") && v.endsWith("'"))) v = v.slice(1, -1);
  v = v.replace(/\\"/g, '"').replace(/\\n/g, ' ');
  return v.replace(/\s+/g, ' ').trim();
}

async function exists(p) {
  try { await fs.access(p); return true; } catch { return false; }
}

let PENDING = null;
async function scan() {
  if (Date.now() - CACHE.at < TTL) return CACHE;
  // 启动预热和第一个请求会同时进来，共用同一次扫描，别把 346 个目录读两遍
  if (!PENDING) PENDING = doScan().finally(() => { PENDING = null; });
  return PENDING;
}

async function doScan() {
  if (Date.now() - CACHE.at < TTL) return CACHE;
  const items = [];
  let dirs = [];
  try { dirs = await fs.readdir(ROOT, { withFileTypes: true }); } catch { dirs = []; }

  for (const d of dirs) {
    if (!d.isDirectory() || d.name.startsWith('.')) continue;
    const abs = path.join(ROOT, d.name);
    const own = path.join(abs, 'SKILL.md');
    const targets = [];
    if (await exists(own)) targets.push({ rel: d.name, abs, file: own, sub: false });
    // 子技能：<包>/<子技能>/SKILL.md，最多下钻一层
    try {
      const kids = await fs.readdir(abs, { withFileTypes: true });
      for (const k of kids) {
        if (!k.isDirectory() || k.name.startsWith('.') || k.name === 'references' || k.name === 'scripts' || k.name === 'assets') continue;
        const kf = path.join(abs, k.name, 'SKILL.md');
        if (await exists(kf)) targets.push({ rel: d.name + '/' + k.name, abs: path.join(abs, k.name), file: kf, sub: true, parent: d.name });
      }
    } catch {}

    for (const t of targets) {
      try {
        const st = await fs.stat(t.file);
        const head = await fs.readFile(t.file, 'utf8');
        const fm = parseFront(head);
        const name = clean(fm.name) || t.rel.split('/').pop();
        let desc = clean(fm.description);
        if (desc.length > MAX_DESC) desc = desc.slice(0, MAX_DESC - 1) + '…';
        items.push({
          key: t.rel,
          name,
          desc,
          version: clean(fm.version),
          parent: t.parent || '',
          sub: !!t.sub,
          files: 0,
          bytes: st.size,
          mtime: st.mtimeMs,
          path: t.abs,
        });
      } catch {}
    }
  }

  // 文件数单独数一遍：只数一层，够表达「这门手艺有多少附件」
  for (const it of items) {
    try {
      const list = await fs.readdir(it.path, { withFileTypes: true });
      it.files = list.filter((x) => x.isFile() && !x.name.startsWith('.')).length;
    } catch { it.files = 0; }
  }

  items.sort((a, b) => a.name.localeCompare(b.name, 'zh-Hans-CN'));
  const byKey = new Map(items.map((i) => [i.key, i]));
  CACHE = { at: Date.now(), items, byKey };
  return CACHE;
}

function inside(root, target) {
  const r = path.resolve(root) + path.sep;
  return path.resolve(target).startsWith(r);
}

export async function summary() {
  const { items } = await scan();
  return {
    ready: true,
    count: items.length,
    path: '/skills/',
    text: items.length ? `${items.length} 个技能，说一声就能用` : '还没装技能',
  };
}

export async function handle(ctx) {
  const p = ctx.p;

  if (p === '/api/skills/list' && ctx.method === 'GET') {
    if (ctx.query.get('fresh')) CACHE.at = 0;
    const { items } = await scan();
    const sort = ctx.query.get('sort') || 'name';
    const list = items.slice();
    if (sort === 'recent') list.sort((a, b) => b.mtime - a.mtime);
    return ctx.json(200, {
      ok: true,
      root: ROOT,
      total: items.length,
      items: list.map((i) => ({
        key: i.key, name: i.name, desc: i.desc, version: i.version,
        sub: i.sub, parent: i.parent, files: i.files, mtime: i.mtime, path: i.path,
      })),
    });
  }

  if ((p === '/api/skills/read' || p === '/api/skills/file') && ctx.method === 'GET') {
    const key = ctx.query.get('dir') || '';
    const c = await scan();
    const it = c.byKey.get(key);
    if (!it) return ctx.json(404, { ok: false, message: '没找到这个技能' });

    let target = path.join(it.path, 'SKILL.md');
    if (p === '/api/skills/file') {
      const rel = (ctx.query.get('file') || '').replace(/^\/+/, '');
      target = path.join(it.path, rel);
      if (!rel || !inside(it.path, target)) return ctx.json(400, { ok: false, message: '文件不在这个技能目录里' });
      if (!TEXT_EXT.has(path.extname(target).toLowerCase())) return ctx.json(400, { ok: false, message: '这种文件不预览' });
    }

    try {
      const st = await fs.stat(target);
      if (!st.isFile()) return ctx.json(400, { ok: false, message: '不是文件' });
      if (st.size > MAX_FILE) return ctx.json(400, { ok: false, message: '文件太大，不在这里看' });
      const text = await fs.readFile(target, 'utf8');

      let files = [];
      if (p === '/api/skills/read') {
        try {
          const list = await fs.readdir(it.path, { withFileTypes: true });
          files = await Promise.all(list
            .filter((x) => x.isFile() && !x.name.startsWith('.'))
            .sort((a, b) => (a.name === 'SKILL.md' ? -1 : b.name === 'SKILL.md' ? 1 : a.name.localeCompare(b.name)))
            .slice(0, 40)
            .map(async (x) => {
              let size = 0;
              try { size = (await fs.stat(path.join(it.path, x.name))).size; } catch {}
              return { name: x.name, size, main: x.name === 'SKILL.md', text: TEXT_EXT.has(path.extname(x.name).toLowerCase()) };
            }));
        } catch {}
      }

      return ctx.json(200, {
        ok: true,
        key: it.key, name: it.name, desc: it.desc, version: it.version,
        path: it.path, file: path.relative(it.path, target) || path.basename(target),
        mtime: it.mtime, files, text,
      });
    } catch {
      return ctx.json(404, { ok: false, message: '文件读不到' });
    }
  }

  return false;
}
