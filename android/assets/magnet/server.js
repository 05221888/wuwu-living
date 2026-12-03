/* 大肥猪 · 磁力房：直连 btbtla，搜索 → 版本 → 磁力链接 */
(function () {
  if (window.nf) return;
  const pending = new Map();
  let seq = 0;
  window.__dfzHttpDone = function (id, payload) {
    const cb = pending.get(String(id));
    if (!cb) return;
    pending.delete(String(id));
    let p;
    try { p = JSON.parse(payload); } catch (e) { p = { status: 0, text: '' }; }
    cb({ status: p.status | 0, ok: (p.status | 0) >= 200 && (p.status | 0) < 300, text: async () => p.text || '' });
  };
  window.nf = function (url) {
    return new Promise(function (resolve, reject) {
      const id = String(++seq);
      pending.set(id, resolve);
      try { window.DFZ.http(id, String(url), '{}'); } catch (e) { pending.delete(id); reject(e); }
    });
  };
})();

const MX_HOST = 'https://www.btbtla.com';

async function mxGet(url) {
  const r = await nf(url);
  if (r.status >= 400) throw new Error('HTTP ' + r.status);
  return await r.text();
}

function decodeEntities(s) {
  return String(s || '').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&#39;/g, "'");
}

async function mxSearch(kw) {
  const html = await mxGet(MX_HOST + '/search/' + encodeURIComponent(kw));
  const re = /<a[^>]+href="(\/detail\/\d+\.html)"[^>]*title="([^"]*)"/g;
  const seen = new Set();
  const items = [];
  let m;
  while ((m = re.exec(html))) {
    const id = m[1];
    if (seen.has(id)) continue;
    seen.add(id);
    items.push({ id: id, title: decodeEntities(m[2]) });
  }
  return { ok: true, items: items.slice(0, 60), total: items.length };
}

async function mxVersions(detailPath) {
  const html = await mxGet(MX_HOST + detailPath);
  const re = /<a[^>]+class="module-row-text[^"]*"[^>]*href="(\/tdown\/\d+\.html)"[^>]*title="([^"]*)"[^>]*>([\s\S]{0,700}?)<\/a>/g;
  const list = [];
  let m;
  while ((m = re.exec(html))) {
    const tdown = m[1];
    const title = decodeEntities(m[2]);
    const body = m[3];
    const sz = body.match(/\[([0-9.]+\s*[KMGT]i?B)\]/);
    list.push({ tdown, title, size: sz ? sz[1] : '', bytes: sz ? toBytes(sz[1]) : 0 });
  }
  list.sort((a, b) => a.bytes - b.bytes);
  return { ok: true, list };
}

function toBytes(text) {
  const m = String(text).match(/([0-9.]+)\s*([KMGT])i?B/i);
  if (!m) return 0;
  const n = parseFloat(m[1]);
  const unit = m[2].toUpperCase();
  const base = { K: 1024, M: 1024 ** 2, G: 1024 ** 3, T: 1024 ** 4 }[unit] || 1;
  return Math.round(n * base);
}

async function mxMagnet(tdownPath) {
  const html = await mxGet(MX_HOST + tdownPath);
  const m = html.match(/magnet:\?xt=urn:btih:[0-9a-zA-Z]+(?:&(?:amp;)?[a-zA-Z]+=[^"'<>\s]*)*/);
  if (!m) throw new Error('这个版本里没找到磁力链接');
  return { ok: true, magnet: decodeEntities(m[0]) };
}

window.__magnetApi = async function (path, qs) {
  const q = new URLSearchParams(qs || '');
  switch (path) {
    case '/api/search': {
      const kw = (q.get('kw') || '').trim();
      if (!kw) throw new Error('缺少关键词');
      return await mxSearch(kw);
    }
    case '/api/versions':
      return await mxVersions(q.get('p') || '');
    case '/api/magnet':
      return await mxMagnet(q.get('p') || '');
    case '/api/health':
      return { ok: true, service: 'dafeizhu-magnet' };
    default:
      throw new Error('接口不存在');
  }
};

/* 手机端统一走 fetch → 原生 /api-proxy（比 JS 桥稳，且不受 CORS 限制） */
(function () {
  function b64u(s) {
    return btoa(unescape(encodeURIComponent(String(s)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  window.nf = function (url, opts) {
    return fetch('/api-proxy?u=' + b64u(url)).then(function (r) {
      return r.text().then(function (t) {
        return {
          status: r.status,
          ok: r.status >= 200 && r.status < 300,
          headers: { get: function (k) { return r.headers.get(k); } },
          text: function () { return Promise.resolve(t); },
          json: function () { return Promise.resolve(JSON.parse(t)); },
          arrayBuffer: function () { return Promise.resolve(new Uint8Array(0).buffer); }
        };
      });
    });
  };
})();
