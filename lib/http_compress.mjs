/**
 * 文本响应的压缩与协商缓存
 *
 * 现状（2026-11-25 实测）：
 *   /book/          102,002 B 明文，无 content-encoding
 *   /               20,491 B
 *   /assets/*.css    18,060 B
 * 全部 `cache-control: no-store` 或只靠 mtime ETag，改不了「每次导航重下 100KB」。
 *
 * 这里只做两件事，且都不改变业务语义：
 *   1. `accept-encoding: gzip` 且类型可压缩且体积 ≥ 1KB → gzip（缓存按内容哈希，命中直接复用）
 *   2. 内容哈希做弱 ETag；`if-none-match` 命中 → 304（省掉整个 body）
 *
 * 为什么用内容哈希而不是 mtime：touch 不改内容时不该让浏览器重新下载；
 * 而「改了没重启」由 hub 的页面快照自己报 stale，不需要让缓存头兼职。
 * 为什么不做 br：Node 自带只有 gzip，引第三方包不值当；gzip 对中文 HTML 已能到 5:1。
 */
import zlib from 'node:zlib';
import { createHash } from 'node:crypto';

const CACHE_MAX = 96;
const cache = new Map(); // key -> { gz, size, etag, at }

const COMPRESSIBLE = new Set([
  'text/html', 'text/plain', 'text/css', 'text/javascript', 'text/xml',
  'application/json', 'application/javascript', 'application/xml',
  'application/xhtml+xml', 'image/svg+xml', 'text/markdown',
]);

export function typeOf(typeHeader) {
  return String(typeHeader || '').split(';')[0].trim().toLowerCase();
}

export function isCompressible(typeHeader) {
  return COMPRESSIBLE.has(typeOf(typeHeader));
}

export function acceptsGzip(req) {
  const ae = String((req && req.headers && req.headers['accept-encoding']) || '');
  if (!ae) return false;
  // gzip;q=0 视为不接受
  const m = /gzip\s*;\s*q=([0-9.]+)/i.exec(ae);
  if (m) return Number(m[1]) > 0;
  return /\bgzip\b/i.test(ae);
}

function hashOf(buf) {
  return createHash('sha1').update(buf).digest('base64url').slice(0, 18);
}

function remember(key, gz, size) {
  if (cache.size >= CACHE_MAX) {
    // 简单 FIFO：这些条目都是可重建的，淘汰最旧即可，不需要精确 LRU
    const first = cache.keys().next().value;
    if (first !== undefined) cache.delete(first);
  }
  cache.set(key, { gz, size, at: Date.now() });
}

/**
 * 把一个 Buffer 准备成可发送的形态。
 * @param {Buffer} buf 原始字节
 * @param {string} type content-type
 * @param {import('node:http').IncomingMessage} req
 * @param {string} [cacheKey] 稳定键（静态文件用 path+mtime+size，内容响应可省略）
 * @returns {{ body: Buffer, etag: string, encoding: 'gzip'|null, rawSize: number }}
 */
export function prepare(buf, type, req, cacheKey) {
  const etag = `W/"${hashOf(buf)}"`;
  if (!isCompressible(type) || buf.length < 1024 || !acceptsGzip(req)) {
    return { body: buf, etag, encoding: null, rawSize: buf.length };
  }
  const key = cacheKey || etag;
  const hit = cache.get(key);
  if (hit && hit.size === buf.length) {
    return { body: hit.gz, etag, encoding: 'gzip', rawSize: buf.length };
  }
  const gz = zlib.gzipSync(buf, { level: zlib.constants.Z_BEST_SPEED });
  remember(key, gz, buf.length);
  return { body: gz, etag, encoding: 'gzip', rawSize: buf.length };
}

/**
 * 直接写一个（可能压缩过的）文本响应，并处理 304。
 * @returns {boolean} true 表示已写响应
 */
export function sendPrepared(req, res, buf, opts = {}) {
  const {
    type = 'text/plain; charset=utf-8',
    code = 200,
    cacheControl = 'no-cache',
    headers = {},
    cacheKey,
    head = false,
  } = opts;

  const prep = prepare(buf, type, req, cacheKey);
  const etag = prep.etag;
  const base = Object.assign({
    'content-type': type,
    'cache-control': cacheControl,
    etag,
    vary: 'accept-encoding',
  }, headers);

  const inm = req && req.headers ? req.headers['if-none-match'] : undefined;
  if (code === 200 && inm && inm.split(',').map(s => s.trim()).includes(etag)) {
    res.writeHead(304, Object.assign({}, base, { 'content-length': '0' }));
    res.end();
    return true;
  }
  if (prep.encoding) base['content-encoding'] = prep.encoding;
  base['content-length'] = prep.body.length;
  res.writeHead(code, base);
  if (head || req.method === 'HEAD') return res.end(), true;
  res.end(prep.body);
  return true;
}
