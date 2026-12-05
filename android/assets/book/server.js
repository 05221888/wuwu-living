/* 大肥猪 · 书房数据层（多书源，手机直连）
   规则引擎在 legado.js：内置 1100+ 条阅读规则书源，按历史成功率调度，
   先到先显；旧版 biqugese（纯数字 id）仍可打开，书架不丢。 */
(function () {
  var LEGACY_SITE = 'https://www.biqugese.com';
  var CACHE = {};
  var SRC = null;
  var SRC_P = null;
  var HEALTH = loadHealth();
  var CHAPS = {};

  function b64u(s) {
    return btoa(unescape(encodeURIComponent(String(s)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  function get(url, ttl) {
    var hit = CACHE[url];
    if (hit && Date.now() - hit.t < (ttl || 600000)) return Promise.resolve(hit.v);
    return fetch('/api-proxy?u=' + b64u(url)).then(function (r) { return r.text(); }).then(function (t) {
      CACHE[url] = { t: Date.now(), v: t };
      return t;
    });
  }

  /* ── 健康度（源成功率，落 localStorage） ── */
  function loadHealth() {
    try { return JSON.parse(localStorage.getItem('dfz_book_health') || '{}'); } catch (e) { return {}; }
  }
  function saveHealth() {
    try { localStorage.setItem('dfz_book_health', JSON.stringify(HEALTH)); } catch (e) { }
  }
  function mark(id, ok) {
    var h = HEALTH[id] || { ok: 0, fail: 0 };
    if (ok) h.ok++; else h.fail++;
    if (h.ok + h.fail > 40) { h.ok = Math.round(h.ok / 2); h.fail = Math.round(h.fail / 2); }
    HEALTH[id] = h;
    if ((h.ok + h.fail) % 5 === 0) saveHealth();
  }

  function loadSources() {
    if (SRC) return Promise.resolve(SRC);
    if (SRC_P) return SRC_P;
    SRC_P = fetch('/book/sources.json').then(function (r) { return r.json(); }).then(function (d) {
      var list = (d && d.sources) || [];
      SRC = list.map(function (s, i) {
        var h = HEALTH[s.u];
        var rate = h ? (h.ok + 1) / (h.ok + h.fail + 2) : 0.5;
        return { s: s, i: i, rate: rate };
      }).sort(function (a, b) { return b.rate - a.rate || a.i - b.i; });
      return SRC;
    }).catch(function () { SRC = []; return SRC; });
    return SRC_P;
  }

  function normKey(s) {
    return String(s || '').replace(/[\s《》「」『』\[\]（）()·:：,，。.、!！?？'"“”]/g, '').toLowerCase();
  }
  function relText(name, nk) {
    var n = normKey(name);
    if (!n) return 0;
    if (n === nk) return 1;
    if (n.indexOf(nk) >= 0) return 0.9;
    if (nk.indexOf(n) >= 0) return 0.75;
    var hit = 0;
    for (var i = 0; i < nk.length; i++) if (n.indexOf(nk.charAt(i)) >= 0) hit++;
    return hit / nk.length * 0.6;
  }
  function rank(list) {
    return list.slice().sort(function (a, b) {
      return (b.rel || 0) - (a.rel || 0) || (a.name.length - b.name.length);
    }).slice(0, 60);
  }

  /* ── 搜索：分波并发 + 先到先显 ── */
  function search(kw, onPartial) {
    var q = String(kw || '').trim();
    if (!q) return Promise.resolve({ ok: true, items: [] });
    var nk = normKey(q);
    var seen = {};
    var items = [];
    var done = 0;
    var lastPush = 0;
    var t0 = Date.now();
    var pending = 0;

    return loadSources().then(function (all) {
      return new Promise(function (resolve) {
        if (!all.length) return resolve({ ok: true, items: [] });
        var first = all.slice(0, 30);
        var second = all.slice(30, 62);
        var third = all.slice(62, 96);
        var finished = false;

        function push() {
          if (finished) return;
          var now = Date.now();
          if (now - lastPush < 250) return;
          lastPush = now;
          if (onPartial) { try { onPartial(rank(items)); } catch (e) { } }
        }
        function finish() {
          if (finished) return;
          finished = true;
          if (onPartial) { try { onPartial(rank(items)); } catch (e) { } }
          resolve({ ok: true, items: rank(items), ms: Date.now() - t0 });
        }
        function run(list) {
          // 并发限 6：WebView 的 /api-proxy 走 Java 同步下载，线程池只有几条，
          // 30 路同时发会全部排队超时（表现为 The user aborted a request）。
          var LIMIT = 6, cursor = 0;
          function one(pair) {
            var src = pair.s;
            pending++;
            window.LEGADO.searchSource(src, q, 9000).then(function (rows) {
              console.log('BK ok ' + String(src.n || src.u).slice(0, 16) + ' rows=' + rows.length);
              done++;
              mark(src.u, true);
              for (var i = 0; i < rows.length; i++) {
                var r = rows[i];
                if (!r || !r.name || !r.url) continue;
                var rel = relText(r.name, nk);
                if (rel < 0.5) continue;
                var key = normKey(r.name) + '|' + normKey(r.author);
                if (seen[key]) continue;
                seen[key] = 1;
                items.push({
                  id: 'k~' + pair.i + '~' + r.url,
                  name: r.name,
                  author: r.author || '',
                  intro: r.intro || '',
                  cover: r.cover || '',
                  url: r.url,
                  src: src.u,
                  rel: rel
                });
              }
              push();
            }, function (e) {
              console.log('BK fail ' + String(src.n || src.u).slice(0, 16) + ' ' + (e && e.message));
              done++;
              mark(src.u, false);
            }).then(function () {
              pending--;
              if (pending === 0) finish();
              pump();
            });
          }
          function pump() {
            while (!finished && cursor < list.length && pending < LIMIT) {
              one(list[cursor++]);
            }
          }
          pump();
        }

        run(first);
        setTimeout(function () { if (!finished) run(second); }, 800);
        setTimeout(function () { if (!finished) run(third); }, 1700);
        var timer = setInterval(function () {
          if (finished) { clearInterval(timer); return; }
          if (Date.now() - t0 > 12000) { clearInterval(timer); finish(); }
          else if (items.length >= 24 && done >= first.length) { clearInterval(timer); finish(); }
        }, 200);
        setTimeout(finish, 12500);
      });
    });
  }

  /* ── 详情 + 目录 ── */
  function srcByIndex(idx) {
    if (!SRC) return null;
    for (var i = 0; i < SRC.length; i++) if (SRC[i].i === idx) return SRC[i].s;
    return null;
  }

  function detail(id) {
    var parts = String(id).split('~');
    if (parts.length < 3) return legacyDetail(id);
    var idx = Number(parts[1]);
    var url = parts.slice(2).join('~');
    return loadSources().then(function () {
      var src = srcByIndex(idx);
      if (!src) throw new Error('书源不在清单里');
      return window.LEGADO.bookInfo(src, url, 8000).then(function (info) {
        var tocUrl = info.tocUrl || url;
        return window.LEGADO.chapterList(src, tocUrl, 9000).then(function (chaps) {
          chaps = orderChaps(chaps);
          CHAPS[id] = chaps;
          saveChaps(id, chaps);
          return {
            ok: true, id: id,
            name: info.name || '', author: info.author || '',
            cat: info.kind || '', cover: info.cover || '',
            intro: info.intro || '', status: info.status || '',
            words: '', chapters: chaps, total: chaps.length
          };
        });
      });
    });
  }

  /* 有的源把「最新章节」倒着排在目录最前面，读起来第一页就是大结局；按章号重排 */
  function orderChaps(list) {
    if (!list || !list.length) return list;
    var nums = list.map(function (c) { var m = /第\s*(\d+)\s*章/.exec(c.t || ''); return m ? Number(m[1]) : null; });
    var hit = nums.filter(function (n) { return n !== null; }).length;
    if (hit < list.length * 0.6) return list;
    var pack = list.map(function (c, i) { return { c: c, n: nums[i] === null ? i : nums[i], i: i }; });
    pack.sort(function (a, b) { return a.n - b.n || a.i - b.i; });
    return pack.map(function (x, i) { x.c.i = i; return x.c; });
  }

  function chapKey(id) { return 'dfz_chaps_' + b64u(id).slice(-40); }
  function saveChaps(id, chaps) {
    try {
      if (chaps.length <= 4000) {
        localStorage.setItem(chapKey(id), JSON.stringify(chaps.map(function (c) { return [c.t, c.u]; })));
      }
    } catch (e) { }
  }
  function loadChaps(id) {
    if (CHAPS[id]) return CHAPS[id];
    try {
      var raw = localStorage.getItem(chapKey(id));
      if (!raw) return null;
      var arr = JSON.parse(raw);
      CHAPS[id] = arr.map(function (p, i) { return { i: i, t: p[0], u: p[1] }; });
      return CHAPS[id];
    } catch (e) { return null; }
  }

  function cleanPara(s) {
    return String(s == null ? '' : s)
      .replace(/<[^>]*>/g, '')
      .replace(/^\s*(?:[a-zA-Z-]+\s*=\s*"[^"]*"\s*)+\/?>\s*/, '')
      .replace(/&nbsp;/g, ' ')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function content(id, i) {
    var chaps = loadChaps(id);
    var use = function (list) {
      var c = list[i];
      if (!c) throw new Error('章节不存在');
      var parts = String(id).split('~');
      if (parts.length < 3) return legacyContent(id, i);
      var src = srcByIndex(Number(parts[1]));
      return window.LEGADO.chapterContent(src, c.u, 9000).then(function (r) {
        return {
          ok: true, title: c.t,
          paras: (r.paras || []).map(cleanPara).filter(function (x) { return x; }),
          words: (r.paras || []).map(cleanPara).join('').length,
          prev: i > 0 ? i - 1 : -1,
          next: i < list.length - 1 ? i + 1 : -1
        };
      });
    };
    if (chaps) return Promise.resolve().then(function () { return use(chaps); });
    return detail(id).then(function (d) { return use(d.chapters); });
  }

  /* ── 旧版 biqugese（纯数字 id）：书架兼容 ── */
  function unesc(s) {
    return String(s || '').replace(/<[^>]*>/g, '').replace(/&nbsp;/g, ' ')
      .replace(/&quot;/g, '"').replace(/&#39;/g, "'").replace(/&lt;/g, '<').replace(/&gt;/g, '>')
      .replace(/&amp;/g, '&').replace(/\s+/g, ' ').trim();
  }
  function legacyDetail(id) {
    return get(LEGACY_SITE + '/book/' + id + '/', 1800000).then(function (h) {
      var name = unesc((h.match(/<h1[^>]*>([\s\S]*?)<\/h1>/) || [])[1] || '');
      var author = unesc((h.match(/作\s*者[：:]\s*(?:<[^>]+>)*([^<]{1,24})/) || [])[1] || '');
      var intro = '';
      var im = h.match(/class="[^"]*novelintro[^"]*"[^>]*>([\s\S]*?)<br\s*\/?>/);
      if (im) intro = unesc(im[1]);
      var chapters = []; var seen = {};
      var re = new RegExp('href="/book/' + id + '/(\\d+)\\.html"[^>]*>([^<]{1,60})<', 'g');
      var m;
      while ((m = re.exec(h))) {
        if (seen[m[1]]) continue; seen[m[1]] = 1;
        chapters.push({ i: chapters.length, cid: m[1], t: unesc(m[2]), u: LEGACY_SITE + '/book/' + id + '/' + m[1] + '.html' });
      }
      chapters = orderChaps(chapters);
      CHAPS[id] = chapters;
      return { ok: true, id: id, name: name, author: author, cat: '', cover: '', intro: intro, status: '', words: '', chapters: chapters, total: chapters.length };
    });
  }
  function legacyContent(id, i) {
    var chapters = CHAPS[id] || [];
    var c = chapters[i];
    if (!c) return Promise.reject(new Error('章节不存在'));
    return get(c.u, 3600000).then(function (h) {
      var title = unesc((h.match(/<title>([^<]*)<\/title>/) || [])[1] || '').split('_')[0];
      var k = h.indexOf('id="chaptercontent"');
      var seg = h;
      if (k >= 0) {
        var gt = h.indexOf('>', k);
        seg = gt > 0 ? h.slice(gt + 1) : h.slice(k);
      }
      seg = seg.replace(/<div[^>]*id="center_tip"[^>]*>[\s\S]*?<\/div>/g, '');
      var cut = seg.length;
      ['class="bottem', 'class="footer', 'id="pb_next"', 'id="pb_prev"'].forEach(function (mk) {
        var p2 = seg.indexOf(mk); if (p2 > 0 && p2 < cut) cut = p2;
      });
      seg = seg.slice(0, cut).replace(/<br\s*\/?>/gi, '\n').replace(/<\/p>/gi, '\n');
      var paras = unesc(seg).split(/\n+/).map(cleanPara).filter(function (x) { return x && x.length > 1; });
      return { ok: true, title: title || c.t, paras: paras, words: paras.join('').length, prev: i > 0 ? i - 1 : -1, next: i < chapters.length - 1 ? i + 1 : -1 };
    });
  }

  /* ── 发现（沿用 biqugese 榜单/分类） ── */
  var TOPS = [
    { k: 'hot', n: '总点击', u: '/top/allvisit.html' },
    { k: 'new', n: '新书榜', u: '/top/newbook.html' },
    { k: 'vote', n: '推荐榜', u: '/top/allvote.html' },
    { k: 'fav', n: '收藏榜', u: '/top/goodnum.html' }
  ];
  var CATS = [
    { k: 'xuanhuan', n: '玄幻' }, { k: 'xianxia', n: '仙侠' },
    { k: 'dushi', n: '都市' }, { k: 'wangyou', n: '网游' },
    { k: 'kehuan', n: '科幻' }, { k: 'kongbu', n: '灵异' },
    { k: 'lishi', n: '历史' }, { k: 'qita', n: '其他' }
  ];
  function parseLegacyList(html) {
    var out = [];
    var i = html.indexOf('librarylist');
    if (i < 0) return out;
    var seg = html.slice(i);
    var end = seg.indexOf('</ul>');
    seg = end > 0 ? seg.slice(0, end) : seg;
    var parts = seg.split('<li>');
    for (var k = 1; k < parts.length; k++) {
      var b = parts[k];
      var href = (b.match(/href="(\/book\/(\d+)\/)"\s+title="([^"]*)"/) || []);
      if (!href[1]) continue;
      var name = unesc((b.match(/class="novelname"[^>]*>([^<]+)</) || [])[1] || href[3] || '');
      var author = unesc((b.match(/作者[：:]\s*<a[^>]*>([^<]+)</) || [])[1] || '');
      out.push({ id: href[2], name: name, author: author, intro: '', cover: '', url: LEGACY_SITE + href[1], cat: '' });
    }
    return out;
  }
  function discover(kind, key) {
    var u;
    if (kind === 'top') {
      var t = TOPS.filter(function (x) { return x.k === key; })[0] || TOPS[0];
      u = LEGACY_SITE + t.u;
    } else {
      u = LEGACY_SITE + '/category/' + (key || 'xuanhuan') + '.html';
    }
    return get(u, 900000).then(function (h) {
      return { ok: true, items: parseLegacyList(h), tops: TOPS, cats: CATS };
    });
  }

  window.BOOK = {
    site: LEGACY_SITE,
    search: search,
    detail: detail,
    content: content,
    discover: discover,
    tops: TOPS,
    cats: CATS,
    sourceCount: function () { return SRC ? SRC.length : 0; }
  };
})();
