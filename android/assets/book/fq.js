/* 大肥猪 · 书房：番茄小说榜单取数（手机直连，不经过电脑）
 *
 * 只用两件事：
 *   1) 榜单页 fanqienovel.com/rank/... 里内嵌的 __INITIAL_STATE__，拿 bookId / 封面 / 字数 / 在读
 *   2) 书页 fanqienovel.com/page/<id> 里同名的 __INITIAL_STATE__，拿书名 / 作者 / 简介 / 分类
 *
 * 为什么非要多拉一次书页：榜单页上的书名、作者、简介是「字体混淆」的
 * （每个字换成私有区码位，靠自定义 woff 才显示成汉字），直接读是乱码；
 * 书页那份 JSON 是干净的。
 */
(function () {
  if (window.FQ) return;

  var BASE = 'https://fanqienovel.com';

  function b64u(s) {
    return btoa(unescape(encodeURIComponent(String(s))))
      .replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }

  function get(url, ttl) {
    var ck = 'dfz_fq_raw2_' + b64u(url).slice(-60);
    try {
      var c = JSON.parse(localStorage.getItem(ck) || 'null');
      if (c && Date.now() - c.t < (ttl || 21600000)) return Promise.resolve(c.v);
    } catch (e) { }
    return fetch('/api-proxy?u=' + b64u(url)).then(function (r) {
      if (!r.ok) throw new Error('HTTP ' + r.status);
      return r.text();
    }).then(function (t) {
      try {
        if (t.length < 200000) localStorage.setItem(ck, JSON.stringify({ t: Date.now(), v: t }));
      } catch (e) { }
      return t;
    });
  }

  /* 从 HTML 里抠出 __INITIAL_STATE__ 的 JSON（按括号配对，跳过字符串里的括号） */
  function stateOf(html) {
    var key = '__INITIAL_STATE__=';
    var i = html.indexOf(key);
    if (i < 0) return null;
    var s = html.slice(i + key.length);
    var depth = 0, inStr = false, esc = false, end = -1;
    for (var k = 0; k < s.length; k++) {
      var ch = s[k];
      if (inStr) {
        if (esc) esc = false;
        else if (ch === '\\') esc = true;
        else if (ch === '"') inStr = false;
        continue;
      }
      if (ch === '"') inStr = true;
      else if (ch === '{') depth++;
      else if (ch === '}') { depth--; if (depth === 0) { end = k + 1; break; } }
    }
    if (end < 0) return null;
    try { return JSON.parse(s.slice(0, end)); } catch (e) { return null; }
  }

  function cover(u) { return String(u || '').replace(/^http:/, 'https:'); }

  /* ── 榜单 ── */
  var BOARDS = [
    { key: 'all', title: '番茄在读榜', sub: '总榜', url: BASE + '/rank' },
    { key: 'city', title: '都市脑洞', sub: '男频', url: BASE + '/rank/1_1_262' },
    { key: 'puzzle', title: '悬疑脑洞', sub: '男频', url: BASE + '/rank/1_1_539' },
    { key: 'xuanhuan', title: '玄幻脑洞', sub: '男频', url: BASE + '/rank/1_1_257' },
    { key: 'trad', title: '传统玄幻', sub: '男频', url: BASE + '/rank/1_1_258' },
    { key: 'gaowu', title: '都市高武', sub: '男频', url: BASE + '/rank/1_1_1014' },
    { key: 'xianxia', title: '东方仙侠', sub: '男频', url: BASE + '/rank/1_1_1140' },
    { key: 'lady', title: '古风世情', sub: '女频', url: BASE + '/rank/2_2_1139' }
  ];
  var turn = 0;
  /* 每按一次「换一批」，四栏往后挪一格，八栏轮着上 */
  function pick(n) {
    n = n || 4;
    var out = [];
    for (var i = 0; i < n; i++) out.push(BOARDS[(turn * 2 + i) % BOARDS.length]);
    turn = (turn + 1) % (BOARDS.length / 2);
    return out;
  }

  /* 有些分类页的 __INITIAL_STATE__ 里混了控制字符，JSON.parse 会直接抛。
     这种情况退回正则抓 rank 段：榜单条目字段顺序固定，按序对齐即可。 */
  function rankByRegex(html) {
    var at = html.indexOf('"rank":{"serverRendered"');
    var region = at >= 0 ? html.slice(at, at + 120000) : html;
    function all(re) {
      var out = [], m;
      var g = new RegExp(re, 'g');
      while ((m = g.exec(region))) out.push(m[1]);
      return out;
    }
    var ids = all('"bookId":"(\\d+)"');
    var cov = all('"thumbUri":"([^"]+)"');
    var wr = all('"wordNumber":(\\d+)');
    var rc = all('"read_count":(\\d+)');
    var lc = all('"lastChapterTitle":"([^"]*)"');
    var out = [];
    for (var i = 0; i < ids.length; i++) {
      out.push({
        id: ids[i], cover: cover(cov[i] || ''),
        words: Number(wr[i] || 0), readers: Number(rc[i] || 0),
        last: String(lc[i] || ''), pos: i + 1
      });
    }
    return out;
  }

  function rankList(url, retry) {
    return get(url, 3600000).catch(function (e) {
      if (retry) throw e;
      return new Promise(function (r) { setTimeout(r, 600); }).then(function () { return rankList(url, true); });
    }).then(function (html) {
      var st = stateOf(html);
      var list = st && st.rank && st.rank.book_list;
      if (!list || !list.length) list = rankByRegex(html);
      if (!list || !list.length) throw new Error('榜单没解析出来');
      var out = [];
      for (var i = 0; i < list.length; i++) {
        var b = list[i];
        if (!b || !b.bookId) continue;
        out.push({
          id: String(b.bookId),
          cover: cover(b.thumbUri),
          words: Number(b.wordNumber || 0),
          readers: Number(b.read_count || b.readCount || 0),
          last: String(b.lastChapterTitle || ''),
          pos: i + 1
        });
      }
      return out;
    });
  }

  /* ── 单本详情（干净文字） ── */
  function meta(id) {
    return get(BASE + '/page/' + id, 86400000).then(function (html) {
      var st = stateOf(html);
      var p = st && st.page;
      if (!p || !p.bookName) throw new Error('书页解析失败');
      var cat = '';
      try {
        var arr = JSON.parse(p.categoryV2 || '[]');
        if (arr && arr.length) cat = String(arr[0].Name || '');
      } catch (e) { }
      if (!cat) cat = String(p.category || '');
      return {
        id: String(p.bookId || id),
        name: String(p.bookName || ''),
        author: String(p.author || ''),
        intro: String(p.abstract || ''),
        cover: cover(p.thumbUri),
        cat: cat,
        words: Number(p.wordNumber || 0),
        readers: Number(p.readCount || 0),
        done: String(p.creationStatus) === '2',
        last: String(p.lastChapterTitle || '')
      };
    });
  }

  function all() {
    var out = [];
    for (var i = 0; i < BOARDS.length; i++) out.push(BOARDS[(turn * 2 + i) % BOARDS.length]);
    turn = (turn + 1) % (BOARDS.length / 2);
    return out;
  }

  window.FQ = { boards: BOARDS, pick: pick, all: all, rank: rankList, meta: meta, _stateOf: stateOf };
})();
