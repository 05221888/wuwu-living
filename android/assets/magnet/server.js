/* 大肥猪 · 磁力房数据层
   多源聚合搜索：core.js 里是工作台那套引擎（10 个可直连源），这里只负责
   把每个请求转成 Java 的 /api-proxy（GET / POST / 302 跟随都在 Java 侧），
   再把结果摊平成 UI 要的字段。 */
(function () {
  if (window.__magnetApi) return;

  function b64u(s) {
    s = unescape(encodeURIComponent(s == null ? '' : String(s)));
    return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  function proxyUrl(url, opts) {
    opts = opts || {};
    var q = '/api-proxy?u=' + b64u(url);
    if (opts.method && String(opts.method).toUpperCase() === 'POST') {
      q += '&m=POST&d=' + b64u(opts.body || '');
    }
    var ck = opts.headers && (opts.headers.cookie || opts.headers.Cookie);
    if (ck) q += '&hc=' + encodeURIComponent(ck);
    return q;
  }

  function fetcher(url, opts) {
    opts = opts || {};
    return fetch(proxyUrl(url, opts), { method: 'GET', cache: 'no-store' })
      .then(function (r) {
        return r.text().then(function (t) { return { status: r.status, body: t, url: url }; });
      });
  }

  /* 测活要复用同一个通道：把它挂到 window 上，页面侧直接拿去问 tracker */
  window.__magFetcher = fetcher;

  function rowsOf(items) {
    var out = [];
    for (var i = 0; i < items.length; i++) {
      var it = items[i];
      if (!it || !it.magnet) continue;
      out.push({
        title: it.title || '(无标题)',
        magnet: it.magnet,
        size: it.size || 0,
        sizeText: it.sizeText || (it.size ? window.MAG.humanSize(it.size) : '-'),
        seeders: (it.seeders == null ? null : it.seeders),
        leechers: (it.leechers == null ? null : it.leechers),
        source: it.source || '',
        sourceLabel: it.sourceLabel || it.source || '',
        cat: it.type || it.cat || '',
        time: it.time || '',
        detail: it.detail || ''
      });
    }
    return out;
  }

  function search(kw) {
    var t0 = Date.now();
    return window.MAG.searchAll(kw, {
      fetcher: fetcher,
      budgetMs: 10000,
      perSourceTimeout: 8000,
      onPartial: function (results) {
        try {
          if (window.__dfzPartial) window.__dfzPartial(rowsOf(window.MAG.finalize(kw, results).items), kw);
        } catch (e) { /* 先到先显失败不影响最终结果 */ }
      }
    }).then(function (res) {
      var okN = 0;
      for (var i = 0; i < res.sources.length; i++) if (res.sources[i].ok && res.sources[i].n > 0) okN++;
      return {
        keyword: kw,
        count: res.count,
        ms: Date.now() - t0,
        sourceOk: okN,
        sourceTotal: res.sources.length,
        items: rowsOf(res.items),
        sources: res.sources.map(function (s) {
          return { id: s.source, label: s.label, ok: !!s.ok, n: s.n || 0, ms: s.ms || 0, error: s.error || '' };
        })
      };
    });
  }

  window.__magnetApi = function (path, qs) {
    var p = new URLSearchParams(qs || '');
    if (path === '/api/search') {
      var kw = (p.get('kw') || '').trim();
      if (!kw) return Promise.reject(new Error('先输入关键词'));
      return search(kw);
    }
    if (path === '/api/sources') {
      return Promise.resolve(window.MAG.SOURCES.map(function (s) { return { id: s.id, label: s.label }; }));
    }
    if (path === '/api/health') {
      return Promise.resolve({ ok: true, sources: window.MAG.SOURCES.length });
    }
    return Promise.reject(new Error('unknown api: ' + path));
  };
})();
