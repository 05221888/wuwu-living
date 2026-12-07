/* 大肥猪 · 书房数据层（多书源，手机直连）
   规则引擎在 legado.js：内置 2800+ 条阅读规则书源，按历史成功率调度，
   先到先显；旧版 biqugese（纯数字 id）仍可打开，书架不丢。 */
(function () {
  var LEGACY_SITE = 'https://www.biqugese.com';
  var CACHE = {};
  var SRC = null;
  var SRC_P = null;
  var HEALTH = loadHealth();
  var CHAPS = {};
  var BOOKMETA = {};    // 详情时的书名/作者，正文里 JS 规则要用
  var SEARCHMETA = {};   // 搜索结果的简介/作者：详情接口抽风时兜底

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
      // x=1 是「阅读 App 专用 JS 源」（番茄酱/大灰狼融合/木里），手机端跑不了，
      // 只在清单里留着，不参与搜索，避免每次都浪费并发去跑必然失败的源
      all = (all || []).filter(function (s) { return !s.x; });
      return new Promise(function (resolve) {
        if (!all.length) return resolve({ ok: true, items: [] });
        // 书源并到 2800+ 之后，只按成功率取前 96 会让新并进来的源永远轮不到。
        // 前 24 个照旧用最稳的；其余 72 个从剩下的池子里随机抽 —— 每次搜索都在试新源，
        // 成功了健康度会把它抬上来，失败的沉下去，跑一阵子自己就收敛了。
        var head = all.slice(0, 24);
        var tail = all.slice(24);
        // 番閱三条是用户点名要试的番茄源，每次搜索都带上（放最前面先跑）
        var pin = all.filter(function (s) { return /番閱/.test((s.s && s.s.n) || ''); });
        if (pin.length) {
          head = pin.concat(head.filter(function (s) { return pin.indexOf(s) < 0; })).slice(0, 28);
          tail = tail.filter(function (s) { return pin.indexOf(s) < 0; });
        }
        for (var si = tail.length - 1; si > 0; si--) {
          var sj = (Math.random() * (si + 1)) | 0;
          var tmp = tail[si]; tail[si] = tail[sj]; tail[sj] = tmp;
        }
        var picked = head.concat(tail.slice(0, 96 - head.length));
        var first = picked.slice(0, 30);
        var second = picked.slice(30, 62);
        var third = picked.slice(62, 96);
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
                SEARCHMETA[r.url] = {
                  name: r.name, author: r.author, intro: r.intro, cover: r.cover || ''
                };
                items.push({
                  id: 'k~' + pair.i + '~' + r.url,
                  name: cleanMeta(r.name),
                  author: cleanMeta(r.author),
                  intro: cleanMeta(r.intro),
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
        var meta = SEARCHMETA[url];
        if (meta && !info.name) {
          info.name = meta.name; info.author = meta.author;
          info.intro = meta.intro; info.cover = info.cover || meta.cover;
        }
        var tocUrl = info.tocUrl || url;
        var book = { bookUrl: url, name: info.name || '', author: info.author || '', tocUrl: tocUrl };
        BOOKMETA[id] = book;
        return window.LEGADO.chapterList(src, tocUrl, 15000, book).then(function (chaps) {
          chaps = orderChaps(chaps);
          CHAPS[id] = chaps;
          saveChaps(id, chaps);
          return {
            ok: true, id: id,
            name: cleanMeta(info.name), author: cleanMeta(info.author),
            cat: cleanMeta(info.kind), cover: info.cover || '',
            intro: cleanMeta(info.intro), status: cleanMeta(info.status),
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

  /* 正文清洗：
     采集站的正文里常夹「最新网址 xxx.com」「请记住本站」「本章未完，点击下一页」
     「笔趣阁」这类推广行，读起来很脏。规则分两层：
       1) 任何一行只要出现网址/推广词，且这一行很短（<=60 字）或是明显的告示句，整行丢掉；
       2) 正文句子中间夹的网址只剪掉网址本身，句子其余部分保留。
     这样既清干净，又不会把剧情里正常的「第 3 章」「他打开手机」误删。 */
  var AD_TEXT = /(笔趣阁|顶点小说|无弹窗|全文阅读|最新章节|更新最快|最快更新|请记住|记住本站|本站网址|本站域名|手机版阅读|手机用户请|百度搜索|一秒记住|收藏本站|加入书签|返回书架|章节目录|投推荐票|求月票|求推荐|求收藏|QQ群|书友群|微信公众号|免责声明|版权归|首发地址|番茄小说|笔趣|顶点|新笔趣|读零|书迷楼|色情|成人内容|本章未完|点击下一页|下一页继续)/i;
  var AD_START = /^(请|本站|最新|记住|手机|百度|搜索|加入|收藏|返回|更多|章节|更新|声明|版权|友情|（?未完待续|\(?未完待续|第?\s*\d+\s*页)/;
  // 黏在正文里的推广词：整行丢弃抓不到时就地删除
  var AD_TOKEN = /(最新网址|最新域名|最新地址|本站网址|本站域名|请记住本站|记住本站|一秒记住|全文阅读|无弹窗|更新最快|最快更新|手机用户请|手机版阅读|加入书签|返回书架|首发地址|笔趣阁|顶点小说|本章未完|点击下一页|下一页继续|番茄小说|书迷楼|顶点文学)/g;
  var URL_RE = /((?:https?|ftp):\/\/|www\.)[^\s，。！？；：、"'“”‘’（）()【】\[\]《》\u4e00-\u9fa5]+/gi;
  var BARE_DOMAIN = /\b[a-z0-9][a-z0-9-]{0,30}\.(?:com|net|org|cc|la|tv|info|xyz|top|me|co|vip|cn|so|tw|us|in|io|app|site|online)\b(?:\/[^\s，。！？；：、"'“”（）()【】]*)?/gi;

  function cleanLine(line) {
    var s = String(line == null ? '' : line);
    s = s.replace(/[\u200b-\u200f\u2028\u2029\ufeff]/g, '');
    s = s.replace(/\u00a0|&nbsp;/g, ' ');
    s = s.replace(/\s+/g, ' ').trim();
    if (!s) return '';
    // 纯符号/分隔线
    if (!/[\u4e00-\u9fa5A-Za-z0-9]/.test(s)) return '';
    var hasUrl = URL_RE.test(s) || BARE_DOMAIN.test(s);
    URL_RE.lastIndex = 0; BARE_DOMAIN.lastIndex = 0;
    var hasAd = AD_TEXT.test(s) || hasUrl;
    if (!hasAd) {
      return s.replace(/\s{2,}/g, ' ').trim();
    }
    // 有推广词/网址：先剪掉，再判断这行还剩多少真内容。
    // 只删「网址 + 推广词」，不像原来那样整行丢，免得把夹了广告的正文一起扔掉。
    s = s.replace(URL_RE, '').replace(BARE_DOMAIN, '');
    s = s.replace(AD_TOKEN, '');
    s = s.replace(/[（(]\s*[）)]/g, '');
    // 剪完常留下「， ，」「。，」这类标点残渣，收两遍
    for (var pass = 0; pass < 2; pass++) {
      s = s.replace(/([，,、；：])\s*([，,、；：。！？])/g, '$2');
    }
    s = s.replace(/\s{2,}/g, ' ').replace(/^[，、；：\s]+/, '').replace(/[，、；：\s]+$/, '').trim();
    var core = s.replace(/[^\u4e00-\u9fa5A-Za-z0-9]/g, '');
    if (core.length < 6) return '';
    return s;
  }

  /* 书名/作者这类短字段也会带脏东西：作者：xxx、夹网址、「最新章节」尾巴 */
  function cleanMeta(s) {
    var v = String(s == null ? '' : s)
      .replace(URL_RE, '').replace(BARE_DOMAIN, '')
      .replace(/^[\s　]*(作\s*者|著\s*者)\s*[:：]?/, '')
      .replace(/(最新章节|全文阅读|无弹窗|笔趣阁)/g, '')
      .replace(/[\u200b-\u200f\ufeff]/g, '')
      .replace(/\s+/g, ' ').trim();
    return v.length > 40 ? v.slice(0, 40) : v;
  }

  function cleanPara(s) {    var raw = String(s == null ? '' : s)
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/(p|div|h\d|li|dd|section|article)>/gi, '\n')
      .replace(/<(p|div|h\d|li|dd|section|article)[^>]*>/gi, '\n')
      .replace(/<[^>]*>/g, '')
      .replace(/&nbsp;/g, ' ')
      .replace(/&quot;/g, '"').replace(/&#39;/g, "'")
      .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&amp;/g, '&');
    var lines = raw.split(/\r?\n+/);
    var out = [];
    for (var i = 0; i < lines.length; i++) {
      var v = cleanLine(lines[i]);
      if (v) out.push(v);
    }
    return out.join('\n').trim();
  }

  function content(id, i) {
    var chaps = loadChaps(id);
    var use = function (list) {
      var c = list[i];
      if (!c) throw new Error('章节不存在');
      var parts = String(id).split('~');
      if (parts.length < 3) return legacyContent(id, i);
      var src = srcByIndex(Number(parts[1]));
      return window.LEGADO.chapterContent(src, c.u, 9000, BOOKMETA[id] || { bookUrl: id }).then(function (r) {
        var ps = [];
        (r.paras || []).forEach(function (x) {
          String(cleanPara(x)).split('\n').forEach(function (y) { if (y) ps.push(y); });
        });
        return {
          ok: true, title: c.t,
          paras: ps,
          words: ps.join('').length,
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
