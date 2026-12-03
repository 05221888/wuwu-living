/* 大肥猪 · 书房数据层（手机直连，不经过电脑）
   书源：biqugese.com（笔趣阁镜像，UTF-8 静态 HTML）
   所有请求统一走 /api-proxy?u=base64url(url)，由 Java 代发，绕开 CORS。 */
(function () {
  var SITE = 'https://www.biqugese.com';
  var CACHE = {};

  function b64u(s) {
    return btoa(unescape(encodeURIComponent(String(s)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }

  function get(url, ttl) {
    var key = url;
    var hit = CACHE[key];
    if (hit && Date.now() - hit.t < (ttl || 600000)) return Promise.resolve(hit.v);
    return fetch('/api-proxy?u=' + b64u(url)).then(function (r) {
      return r.text();
    }).then(function (t) {
      CACHE[key] = { t: Date.now(), v: t };
      return t;
    });
  }

  function unesc(s) {
    return String(s || '')
      .replace(/<[^>]*>/g, '')
      .replace(/&nbsp;/g, ' ')
      .replace(/&quot;/g, '"')
      .replace(/&#39;/g, "'")
      .replace(/&lt;/g, '<')
      .replace(/&gt;/g, '>')
      .replace(/&amp;/g, '&')
      .replace(/\s+/g, ' ')
      .trim();
  }

  function abs(u) {
    if (!u) return '';
    if (u.indexOf('//') === 0) return 'https:' + u;
    if (u.charAt(0) === '/') return SITE + u;
    return u;
  }

  /* 解析 librarylist 列表（搜索 / 分类 / 排行通用） */
  function parseList(html) {
    var out = [];
    var i = html.indexOf('librarylist');
    if (i < 0) return out;
    var seg = html.slice(i);
    var end = seg.indexOf('</ul>');
    seg = end > 0 ? seg.slice(0, end) : seg;
    var parts = seg.split('<li>');
    for (var k = 1; k < parts.length; k++) {
      var b = parts[k];
      var href = (b.match(/href="(\/book\/\d+\/)"\s+title="([^"]*)"/) || b.match(/href="(\/book\/\d+\/)"/) || []);
      if (!href[1]) continue;
      var id = (href[1].match(/\/book\/(\d+)\//) || [])[1];
      var name = unesc((b.match(/class="novelname"[^>]*>([^<]+)</) || [])[1] || href[2] || '');
      if (!name) continue;
      var author = unesc((b.match(/作者[：:]\s*<a[^>]*>([^<]+)</) || [])[1] || '');
      var cat = unesc((b.match(/分类[：:]\s*<a[^>]*>([^<]+)</) || [])[1] || '');
      var intro = unesc((b.match(/class="intro"[^>]*>([\s\S]*?)<\/p>/) || [])[1] || '');
      var cover = abs((b.match(/<img[^>]+src="([^"]+)"[^>]*alt=/) || [])[1] || '');
      out.push({ id: id, name: name, author: author, cat: cat, intro: intro, cover: cover, url: SITE + href[1] });
    }
    return out;
  }

  function search(kw) {
    var u = SITE + '/search/result.html?searchkey=' + encodeURIComponent(kw);
    return get(u, 300000).then(function (h) {
      var items = parseList(h);
      return { ok: true, items: items, total: items.length };
    });
  }

  /* 详情 + 全量目录 */
  function detail(bookId) {
    var u = SITE + '/book/' + bookId + '/';
    return get(u, 1800000).then(function (h) {
      var name = unesc((h.match(/<h1[^>]*>([\s\S]*?)<\/h1>/) || [])[1] || '');
      var author = unesc((h.match(/作\s*者[：:]\s*(?:<[^>]+>)*([^<]{1,24})/) || [])[1] || '');
      var cat = unesc((h.match(/类\s*别[：:]\s*(?:<[^>]+>)*([^<]{1,16})/) || [])[1] || '');
      var cover = '';
      var cm = h.match(/class="novelinfo-r"[\s\S]{0,200}?<img[^>]+src="([^"]+)"/);
      if (cm) {
        var raw = cm[1];
        var dup = raw.match(/https?:\/\/[^]*?(https?:\/\/[^\s"']+)$/);
        cover = dup ? dup[1] : abs(raw);
      }
      var intro = '';
      var im = h.match(/class="[^"]*novelintro[^"]*"[^>]*>([\s\S]*?)<br\s*\/?>/)
        || h.match(/class="[^"]*novelintro[^"]*"[^>]*>([\s\S]*?)<\/div>/)
        || h.match(/class="[^"]*intro[^"]*"[^>]*>([\s\S]*?)<\/(?:div|p)>/);
      if (im) intro = unesc(im[1]);

      var chapters = [];
      var seen = {};
      var re = new RegExp('href="/book/' + bookId + '/(\\d+)\\.html"[^>]*>([^<]{1,60})<', 'g');
      var m;
      while ((m = re.exec(h))) {
        var cid = m[1];
        if (seen[cid]) continue;
        seen[cid] = 1;
        chapters.push({ i: parseInt(cid, 10), t: unesc(m[2]), u: SITE + '/book/' + bookId + '/' + cid + '.html' });
      }
      chapters.sort(function (a, b) { return a.i - b.i; });

      var status = unesc((h.match(/状\s*态[：:]\s*(?:<[^>]+>)*([^<]{1,10})/) || [])[1] || '');
      var words = unesc((h.match(/字\s*数[：:]\s*(?:<[^>]+>)*([^<]{1,16})/) || [])[1] || '');

      return {
        ok: true, id: bookId, name: name, author: author, cat: cat, cover: cover,
        intro: intro, status: status, words: words,
        chapters: chapters, total: chapters.length
      };
    });
  }

  /* 章节正文 */
  function content(bookId, chapId) {
    var u = SITE + '/book/' + bookId + '/' + chapId + '.html';
    return get(u, 3600000).then(function (h) {
      var title = unesc((h.match(/<title>([^<]*)<\/title>/) || [])[1] || '').split('_')[0];
      var i = h.indexOf('id="chaptercontent"');
      var seg = i >= 0 ? h.slice(i) : h;
      seg = seg.replace(/<div[^>]*id="center_tip"[^>]*>[\s\S]*?<\/div>/g, '');
      var ends = ['class="bottem', 'class="footer', 'id="pb_next"', 'id="pb_prev"'];
      var cut = seg.length;
      for (var k = 0; k < ends.length; k++) {
        var p = seg.indexOf(ends[k]);
        if (p > 0 && p < cut) cut = p;
      }
      seg = seg.slice(0, cut);

      var paras = [];
      var re = /<p[^>]*>([\s\S]*?)<\/p>/g;
      var m;
      while ((m = re.exec(seg))) {
        var t = unesc(m[1]);
        if (!t) continue;
        if (/最新网址|biqugese|wuquge|一秒记住|请收藏|本章未完|点击下一页|加入书签|手机阅读|笔趣阁/.test(t)) continue;
        paras.push(t);
      }
      if (!paras.length) {
        var plain = unesc(seg.replace(/<br\s*\/?>/g, '\n'));
        plain = plain.replace(/最新网址[^\n]*/g, '');
        paras = plain.split('\n').map(function (s) { return s.trim(); }).filter(Boolean);
      }

      var prev = null, next = null;
      var ar = /<a[^>]+href="(\/book\/\d+\/(\d+)\.html)"[^>]*>([\s\S]*?)<\/a>/g;
      var am;
      while ((am = ar.exec(h))) {
        var txt = unesc(am[3]);
        if (!prev && txt.indexOf('上一章') >= 0) prev = { i: parseInt(am[2], 10), u: SITE + am[1] };
        if (!next && txt.indexOf('下一章') >= 0) next = { i: parseInt(am[2], 10), u: SITE + am[1] };
      }

      return { ok: true, title: title, paras: paras, prev: prev, next: next, words: paras.join('').length };
    });
  }

  /* 发现：排行榜 / 分类 */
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

  function discover(kind, key) {
    var u;
    if (kind === 'top') {
      var t = TOPS.filter(function (x) { return x.k === key; })[0] || TOPS[0];
      u = SITE + t.u;
    } else {
      u = SITE + '/category/' + (key || 'xuanhuan') + '.html';
    }
    return get(u, 900000).then(function (h) {
      var items = parseList(h);
      return { ok: true, items: items, tops: TOPS, cats: CATS };
    });
  }

  window.BOOK = {
    site: SITE,
    search: search,
    detail: detail,
    content: content,
    discover: discover,
    tops: TOPS,
    cats: CATS
  };
})();
