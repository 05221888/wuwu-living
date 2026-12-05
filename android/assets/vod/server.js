/* 大肥猪 · 视频房：沿用电脑端 请看 的前端与解析规则，数据在手机上直接取 */

const VOD_SITES = [
  // 红果短剧：自有源，不是苹果CMS采集站，由 hg-source.js 适配成同一形状。
  // local:true 表示「不按 base 拼 URL，走自己的取数逻辑」。
  { id: 'hg', name: '红果短剧', base: '', local: true },
  // 下面几家是 2026-12 从手机上逐条实测能连通的（同一批 20 多个站里
  // 量子 / 天堂 / 暴风 / 红牛 / 极速 / 索尼 / 无尽 / 快车 / 如意 / 天空 /
  // 香雅 / 辣椒 / 1080 / 360 等全部 DNS 不通或 403，直接连不上，只能撤掉）。
  // 光速是短剧存量最多的（搜「短剧」60 集起，带 gsm3u8 线路）。
  { id: 'gszy', name: '光速', base: 'https://api.guangsuapi.com/api.php/provide/vod/' },
  { id: 'ffzy', name: '非凡', base: 'https://api.ffzyapi.com/api.php/provide/vod/' },
  { id: 'modu', name: '魔都', base: 'https://caiji.moduapi.cc/api.php/provide/vod/' },
  { id: 'bdzy', name: '百度', base: 'https://api.apibdzy.com/api.php/provide/vod/' },
  { id: 'uku', name: 'U酷', base: 'https://api.ukuapi88.com/api.php/provide/vod/' }
];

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
    cb({
      status: p.status | 0,
      ok: (p.status | 0) >= 200 && (p.status | 0) < 300,
      headers: { get: k => String(k).toLowerCase() === 'content-type' ? (p.type || '') : null },
      text: async () => p.text || '',
      json: async () => JSON.parse(p.text || '{}')
    });
  };
  window.nf = function (url, opts) {
    opts = opts || {};
    return new Promise(function (resolve, reject) {
      const id = String(++seq);
      pending.set(id, resolve);
      try { window.DFZ.http(id, String(url), JSON.stringify(opts.headers || {})); }
      catch (e) { pending.delete(id); reject(e); }
    });
  };
})();

async function vodHttpGet(url, referer) {
  const r = await nf(url, { headers: referer ? { Referer: referer } : {} });
  return { status: r.status, text: await r.text() };
}

function vodSiteById(id) {
  return VOD_SITES.find(s => s.id === id) || null;
}

function vodKeyOf(name) {
  return String(name || '').replace(/[\s\[\]【】()（）《》·\-_:：!！?？,，。.]/g, '').toLowerCase();
}

async function vodSearchSite(site, wd) {
  const t0 = Date.now();
  // 自有源（红果）：交给适配层，统一转成 {source, sourceName, ok, list} 形状
  if (site.local) {
    const src = window.__hgSource;
    if (!src || src.id !== site.id) {
      return { source: site.id, sourceName: site.name, ok: false, ms: 0, count: 0, list: [], error: '适配层未加载' };
    }
    const r = await src.search(wd);
    return {
      source: site.id, sourceName: site.name,
      ok: r.ok !== false, ms: r.ms || (Date.now() - t0),
      count: (r.list || []).length, list: r.list || [],
      error: r.error
    };
  }
  const url = site.base + '?ac=detail&wd=' + encodeURIComponent(wd);
  try {
    const r = await vodHttpGet(url);
    if (r.status >= 400) throw new Error('HTTP ' + r.status);
    const j = JSON.parse(r.text);
    const list = (j.list || []).map(v => normItem(v, site));
    return { source: site.id, sourceName: site.name, ok: true, ms: Date.now() - t0, count: list.length, list };
  } catch (e) {
    return { source: site.id, sourceName: site.name, ok: false, ms: Date.now() - t0, count: 0, list: [], error: String(e && e.message || e) };
  }
}

async function vodSearch(wd) {
  const t0 = Date.now();
  const SITE_TIMEOUT = 9000;
  const stats = await Promise.all(VOD_SITES.map(s => {
    return Promise.race([
      vodSearchSite(s, wd),
      new Promise(res => setTimeout(() => res({ source: s.id, sourceName: s.name, ok: false, ms: SITE_TIMEOUT, count: 0, list: [], error: 'timeout' }), SITE_TIMEOUT))
    ]);
  }));
  const groups = new Map();
  for (const st of stats) {
    for (const it of st.list) {
      const k = vodKeyOf(it.name);
      if (!k) continue;
      if (!groups.has(k)) {
        groups.set(k, {
          id: it.id, source: it.source, sourceName: it.sourceName,
          name: it.name, sub: it.sub, year: it.year, area: it.area, type: it.type,
          remarks: it.remarks, pic: it.pic, score: it.score, blurb: it.blurb,
          sources: []
        });
      }
      const g = groups.get(k);
      if (!g.pic && it.pic) g.pic = it.pic;
      if (!g.year && it.year) g.year = it.year;
      if (!g.type && it.type) g.type = it.type;
      if (!g.remarks && it.remarks) g.remarks = it.remarks;
      g.sources.push({ id: it.id, source: it.source, sourceName: it.sourceName });
    }
  }
  const kw = wd;
  const items = Array.from(groups.values());
  items.forEach(it => { it.rel = relevance(it.name, kw); });
  items.sort((a, b) => (b.rel - a.rel) || (b.year - a.year) || (b.sources.length - a.sources.length));
  return {
    ok: true,
    items,
    merged: items.length,
    stats: stats.map(s => ({ source: s.source, sourceName: s.sourceName, ok: s.ok, ms: s.ms, count: s.count, error: s.error })),
    totalSources: VOD_SITES.length,
    pending: 0,
    ms: Date.now() - t0
  };
}

async function vodDetail(id, sourceId) {
  const site = vodSiteById(sourceId);
  if (!site) throw new Error('未知源: ' + sourceId);
  if (site.local) {
    const src = window.__hgSource;
    if (!src || src.id !== site.id) throw new Error('红果适配层未加载');
    const d = await src.detail(id);
    if (!d.sources || !d.sources.length) throw new Error('这部剧没取到分集');
    return { ok: true, item: d.item, sources: d.sources };
  }
  const r = await vodHttpGet(site.base + '?ac=detail&ids=' + encodeURIComponent(id));
  if (r.status >= 400) throw new Error('HTTP ' + r.status);
  const j = JSON.parse(r.text);
  const v = (j.list || [])[0];
  if (!v) throw new Error('没找到该条目');
  const base = normItem(v, site);
  const sources = parsePlaySources(v.vod_play_from, v.vod_play_url).map(s => ({
    source: site.id, sourceName: site.name, flag: s.flag, episodes: s.episodes
  }));
  delete base.playFrom;
  delete base.playUrl;
  return { ok: true, item: base, sources };
}

async function vodExpandShare(u) {
  const r = await vodHttpGet(u);
  const t = String(r.text || '');
  // 各家分享页写法不一样：量子是 const url = "...", 光速(gsuus) 是
  // const vid = '.../index.m3u8'。两种都认，最后再兜一个「裸 m3u8 链接」。
  let out = '';
  const m = t.match(/const\s+url\s*=\s*"([^"]+)"/)
    || t.match(/const\s+vid\s*=\s*['"]([^'"]+)['"]/)
    || t.match(/https?:\/\/[^'"\s\\]+\.m3u8[^'"\s\\]*/);
  if (m) out = m[1] || m[0];
  if (!out) throw new Error('这个分享页里没找到播放地址');
  if (out.startsWith('/')) {
    const o = new URL(u);
    out = o.protocol + '//' + o.host + out;
  }
  return out;
}

async function vodResolve(raw) {
  let u = String(raw || '').trim();

  // 红果：地址是 hongguo://<vid> 这种不透明标识，不是真 URL。
  // 真片源要现取（带时效签名），而且是 CENC 密文，必须原生解密后
  // 由本机端口供给播放器 —— 所以这里返回 kind:'local' 加本机地址。
  const hg = window.__hgSource;
  if (hg && hg.owns(u)) {
    const vid = hg.vidOf(u);
    const r = await hg.prepare(vid);
    return {
      ok: true,
      url: u,
      kind: 'local',
      m3u8: r.playUrl,
      codec: r.codec || '',
      quality: r.quality || '',
      size: r.size || 0,
      ms: r.ms || 0
    };
  }

  // 采集站常见的「一集一个播放页」：地址不是媒体文件，页面里才藏着 m3u8。
  // 光速的 gsm3u8 线路、量子的 share 线路都是这个套路，所以只要不像媒体地址
  // 就先当分享页解一下；解不出来再用原地址（有的站直接给 mp4/m3u8）。
  if (/^https?:/i.test(u) && !/\.(m3u8|mp4|flv)(\?|$)/i.test(u)) {
    try { u = await vodExpandShare(u); } catch (e) { /* 不是分享页，继续用原地址 */ }
  }
  if (/\/share\//i.test(u)) u = await vodExpandShare(u);
  if (!/^https?:\/\//i.test(u)) throw new Error('地址无效');
  return { ok: true, url: u, kind: 'hls', m3u8: '/proxy?u=' + b64u(u) };
}

window.__vodApi = async function (path, qs) {
  const q = new URLSearchParams(qs || '');
  switch (path) {
    case '/api/pool':
      return {
        ok: true,
        pool: {
          active: VOD_SITES.length,
          version: 'app',
          endpoints: VOD_SITES.map(s => ({ id: s.id, name: s.name, base: s.base, cooldownLeft: 0, ok: true, priority: 1 }))
        }
      };
    case '/api/search': {
      const wd = (q.get('wd') || '').trim();
      if (!wd) throw new Error('缺少 wd');
      return await vodSearch(wd);
    }
    case '/api/detail':
      return await vodDetail(q.get('id') || '', q.get('source') || '');
    case '/api/resolve':
      return await vodResolve(unb64u(q.get('u') || ''));
    case '/api/health':
      return { ok: true, service: 'dafeizhu-vod' };
    default:
      throw new Error('接口不存在: ' + path);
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
