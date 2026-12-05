/* 大肥猪 · 书房规则引擎（Legado 阅读 3.0 规则子集，浏览器版）
   只用 DOM + fetch(/api-proxy)，不依赖 Node 的 cheerio/vm。
   支持：CSS 选择器 / class.x / tag.x / id.x / text.x / children 链、索引与切片、
        @text @html @href @src @content @title @ownText 取值、##正则##替换、
        || 备选、{{key}} {{page}} 模板、$ JSONPath 基础。 */
(function () {
  if (window.LEGADO) return;

  var ACCESSORS = { text: 1, html: 1, ownText: 1, textNodes: 1, href: 1, src: 1, content: 1, title: 1, value: 1 };

  /* ───────── 工具 ───────── */
  function b64u(s) {
    s = unescape(encodeURIComponent(s == null ? '' : String(s)));
    return btoa(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  function collapse(v) {
    return String(v == null ? '' : v)
      .replace(/\u00a0/g, ' ')
      .replace(/[ \t\u3000]+/g, ' ')
      .replace(/\s*\n\s*/g, '\n')
      .trim();
  }
  function abs(u, base) {
    if (!u) return '';
    try { return new URL(String(u).trim(), base || undefined).href; } catch (e) { return String(u).trim(); }
  }
  function baseOf(u) { return String(u || '').split('#')[0]; }

  function fetchText(url, opts) {
    opts = opts || {};
    var q = '/api-proxy?u=' + b64u(url);
    if (opts.body != null) q += '&m=POST&d=' + b64u(opts.body);
    if (opts.headers && opts.headers.cookie) q += '&hc=' + encodeURIComponent(opts.headers.cookie);
    var ctl = typeof AbortController !== 'undefined' ? new AbortController() : null;
    var timer = setTimeout(function () { if (ctl) ctl.abort(); }, opts.timeout || 7000);
    return fetch(q, { cache: 'no-store', signal: ctl ? ctl.signal : undefined })
      .then(function (r) { return r.text().then(function (t) { return { status: r.status, text: t }; }); })
      .then(function (v) { clearTimeout(timer); return v; }, function (e) { clearTimeout(timer); throw e; });
  }

  function parseDoc(html) {
    return new DOMParser().parseFromString(String(html || ''), 'text/html');
  }

  /* ───────── 模板 {{key}} ───────── */
  function renderTpl(str, ctx, encode) {
    var text = String(str == null ? '' : str);
    for (var guard = 0; guard < 12; guard++) {
      var open = text.lastIndexOf('{{');
      if (open < 0) break;
      var close = text.indexOf('}}', open + 2);
      if (close < 0) break;
      var inner = text.slice(open + 2, close).trim();
      var val = '';
      if (inner === 'key') val = String(ctx.key == null ? '' : ctx.key);
      else if (inner === 'page') val = String(ctx.page || 1);
      else if (inner === 'searchKey') val = String(ctx.key == null ? '' : ctx.key);
      else if (inner === 'baseUrl') val = String(ctx.baseUrl || '');
      else if (ctx.vars && inner in ctx.vars) val = String(ctx.vars[inner] == null ? '' : ctx.vars[inner]);
      else if (inner.charAt(0) === '$' && ctx.json) val = scalarFromJson(jsonPath(ctx.json, inner));
      else if (/^page\s*-\s*1$/.test(inner)) val = String((ctx.page || 1) - 1);
      if (encode && (inner === 'key' || inner === 'searchKey')) val = encodeURIComponent(val);
      text = text.slice(0, open) + val + text.slice(close + 2);
    }
    if (encode) text = text.replace(/<key>/g, function () { return encodeURIComponent(String(ctx.key || '')); });
    else text = text.replace(/<key>/g, String(ctx.key || ''));
    return text;
  }

  /* ───────── 索引解析 class.a.0 / [0] / !0 / :0:5 ───────── */
  function parseToken(token) {
    var clean = String(token || '').trim();
    var index = null, removeIndex = null, slice = null, exclude = null;
    var m = clean.match(/%%([^%]+)$/);
    if (m) { exclude = m[1]; clean = clean.slice(0, m.index); }
    m = clean.match(/!(-?\d+)/);
    if (m) { removeIndex = Number(m[1]); clean = clean.replace(/!(-?\d+)/, ''); }
    m = clean.match(/:eq\((-?\d+)\)/i);
    if (m) { index = Number(m[1]); clean = clean.replace(/:eq\((-?\d+)\)/i, ''); }
    m = clean.match(/:(-?\d+):(-?\d+)/);
    if (m) { slice = [Number(m[1]), Number(m[2])]; clean = clean.replace(/:(-?\d+):(-?\d+)/, ''); }
    clean = clean.replace(/:[-\d]+/g, '');
    m = clean.match(/^(.*)\.(-?\d+)$/);
    if (m && m[1] && !m[1].endsWith('.')) { index = Number(m[2]); clean = m[1]; }
    m = clean.match(/^(.*)\[(-?\d+)\]$/);
    if (m) { index = Number(m[2]); clean = m[1]; }
    return { clean: clean, index: index, removeIndex: removeIndex, slice: slice, exclude: exclude };
  }

  function pickIndex(list, idx) {
    if (!list || !list.length || idx == null) return list || [];
    var real = idx < 0 ? list.length + idx : idx;
    return real >= 0 && real < list.length ? [list[real]] : [];
  }

  /* ───────── DOM 选择 ───────── */
  function descendants(node, out) {
    var kids = node.children || [];
    for (var i = 0; i < kids.length; i++) {
      out.push(kids[i]);
      descendants(kids[i], out);
    }
    return out;
  }
  function walk(node, pred, found) {
    var kids = node.children || [];
    for (var i = 0; i < kids.length; i++) {
      if (pred(kids[i])) found.push(kids[i]);
      walk(kids[i], pred, found);
    }
  }

  var KNOWN_TAGS = ('a div span p ul ol li dl dt dd tr td th table tbody thead h1 h2 h3 h4 h5 img em b strong ' +
    'section article header footer nav figure figcaption br font center').split(' ');

  function chainNodes(nodes, token) {
    if (!nodes || !nodes.length || !token) return nodes || [];
    var p = parseToken(token);
    var clean = p.clean;
    if (!clean) return nodes;
    var next = [];
    var lower = clean.toLowerCase();

    if (clean === 'children') {
      for (var i = 0; i < nodes.length; i++) {
        var ch = nodes[i].children || [];
        for (var j = 0; j < ch.length; j++) next.push(ch[j]);
      }
    } else if (lower.indexOf('tag.') === 0) {
      var tag = lower.slice(4).replace(/[^a-z0-9]/g, '');
      for (var a = 0; a < nodes.length; a++) walk(nodes[a], function (c) { return c.tagName && c.tagName.toLowerCase() === tag; }, next);
    } else if (lower.indexOf('class.') === 0) {
      var cls = clean.slice(6).split('.')[0];
      for (var b = 0; b < nodes.length; b++) {
        walk(nodes[b], function (c) {
          var cn = c.getAttribute ? (c.getAttribute('class') || '') : '';
          var parts = cn.split(/\s+/);
          for (var k = 0; k < parts.length; k++) if (parts[k] === cls || (parts[k] && parts[k].indexOf(cls) === 0)) return true;
          return false;
        }, next);
      }
    } else if (lower.indexOf('id.') === 0) {
      var id = clean.slice(3).split('.')[0];
      for (var c2 = 0; c2 < nodes.length; c2++) walk(nodes[c2], function (c) { return c.getAttribute && c.getAttribute('id') === id; }, next);
    } else if (lower.indexOf('text.') === 0) {
      var want = clean.slice(5);
      for (var d = 0; d < nodes.length; d++) {
        walk(nodes[d], function (c) { return String(c.textContent || '').indexOf(want) >= 0; }, next);
      }
    } else if (/^[a-z0-9]+$/.test(lower) && KNOWN_TAGS.indexOf(lower) >= 0) {
      for (var e = 0; e < nodes.length; e++) walk(nodes[e], function (c) { return c.tagName && c.tagName.toLowerCase() === lower; }, next);
    } else {
      // 交给原生 CSS
      try {
        for (var f = 0; f < nodes.length; f++) {
          var root = nodes[f];
          if (root.nodeType === 9) {
            var all = root.querySelectorAll(clean);
            for (var g = 0; g < all.length; g++) next.push(all[g]);
            continue;
          }
          if (root.matches && root.matches(clean)) next.push(root);
          var found = root.querySelectorAll(clean);
          for (var h = 0; h < found.length; h++) next.push(found[h]);
        }
      } catch (err) { next = []; }
    }

    if (p.slice) next = next.slice(Math.max(0, p.slice[0] < 0 ? next.length + p.slice[0] : p.slice[0]),
      Math.max(0, p.slice[1] < 0 ? next.length + p.slice[1] : p.slice[1]));
    next = pickIndex(next, p.index);
    if (p.removeIndex != null) {
      var real = p.removeIndex < 0 ? next.length + p.removeIndex : p.removeIndex;
      next = next.filter(function (_, i) { return i !== real; });
    }
    if (p.exclude != null) next = next.filter(function (n) { return String(n.textContent || '').indexOf(p.exclude) < 0; });
    return next;
  }

  function ownText(node) {
    var out = '';
    var kids = node.childNodes || [];
    for (var i = 0; i < kids.length; i++) if (kids[i].nodeType === 3) out += kids[i].nodeValue;
    return out;
  }

  function extractNodes(nodes, accessor) {
    if (!nodes || !nodes.length) return '';
    var out = [];
    for (var i = 0; i < nodes.length; i++) {
      var n = nodes[i];
      var v = '';
      if (accessor === 'html') v = n.innerHTML || '';
      else if (accessor === 'ownText' || accessor === 'textNodes') v = ownText(n);
      else if (accessor === 'href') v = n.getAttribute ? (n.getAttribute('href') || '') : '';
      else if (accessor === 'src') v = n.getAttribute ? (n.getAttribute('src') || n.getAttribute('data-src') || n.getAttribute('data-original') || '') : '';
      else if (accessor === 'content') v = n.getAttribute ? (n.getAttribute('content') || '') : '';
      else if (accessor === 'title') v = n.getAttribute ? (n.getAttribute('title') || '') : '';
      else if (accessor === 'value') v = n.getAttribute ? (n.getAttribute('value') || '') : '';
      else if (accessor === 'text') v = n.textContent || '';
      else v = n.getAttribute ? (n.getAttribute(accessor) || n.textContent || '') : (n.textContent || '');
      out.push(v);
    }
    if (accessor === 'html') return out.join('');
    return collapse(out.map(function (x) { return collapse(x); }).filter(Boolean).join(' '));
  }

  function applyRegex(value, suffix) {
    var text = String(value == null ? '' : value);
    if (!suffix) return collapse(text);
    var parts = String(suffix).split('##');
    var pattern = parts[0];
    var replacement = parts[1] == null ? '' : parts[1];
    if (!pattern) return collapse(text);
    try { return collapse(text.replace(new RegExp(pattern, 'g'), replacement)); }
    catch (e) { return collapse(text); }
  }

  /* ───────── JSONPath（基础） ───────── */
  function isJsonPath(rule) { return /^\$[\[\.]/.test(String(rule || '').trim()); }

  function jsonPath(root, path) {
    var p = String(path || '').trim();
    if (!p) return [];
    p = p.replace(/^\$/, '');
    var segs = [];
    var re = /\.\.([\w$]+)|\.([\w$]+)|\[(\d+|\*|'[^']*'|"[^"]*")\]/g;
    var m;
    while ((m = re.exec(p))) {
      if (m[1]) segs.push({ type: 'deep', key: m[1] });
      else if (m[2]) segs.push({ type: 'key', key: m[2] });
      else {
        var t = m[3];
        if (t === '*') segs.push({ type: 'wild' });
        else if (/^\d+$/.test(t)) segs.push({ type: 'index', idx: Number(t) });
        else segs.push({ type: 'key', key: t.replace(/^['"]|['"]$/g, '') });
      }
    }
    var cur = [root];
    for (var i = 0; i < segs.length; i++) {
      var s = segs[i], nx = [];
      for (var j = 0; j < cur.length; j++) {
        var item = cur[j];
        if (item == null) continue;
        if (s.type === 'key') { if (typeof item === 'object' && s.key in item) nx.push(item[s.key]); }
        else if (s.type === 'index') { if (Array.isArray(item) && item[s.idx] != null) nx.push(item[s.idx]); }
        else if (s.type === 'wild') {
          if (Array.isArray(item)) nx = nx.concat(item);
          else if (typeof item === 'object') nx = nx.concat(Object.keys(item).map(function (k) { return item[k]; }));
        } else if (s.type === 'deep') {
          (function dig(o) {
            if (o == null || typeof o !== 'object') return;
            if (Array.isArray(o)) { o.forEach(dig); return; }
            if (s.key in o) nx.push(o[s.key]);
            Object.keys(o).forEach(function (k) { dig(o[k]); });
          })(item);
        }
      }
      cur = nx;
    }
    return cur;
  }

  function scalarFromJson(values) {
    if (values == null) return '';
    var arr = Array.isArray(values) ? values : [values];
    for (var i = 0; i < arr.length; i++) {
      var v = arr[i];
      if (v == null) continue;
      if (typeof v === 'object') continue;
      var s = collapse(v);
      if (s) return s;
    }
    return '';
  }

  /* ───────── 规则求值 ───────── */
  function evaluate(rule, ctx) {
    if (rule == null || rule === '') return '';
    var text = String(rule);
    if (text.indexOf('@js') >= 0 || text.indexOf('<js>') >= 0) {
      // 拿不到 JS 规则就退掉脚本部分
      text = text.replace(/<js>[\s\S]*?<\/js>/gi, '').replace(/@js:[\s\S]*$/, '');
      if (!text) return '';
    }
    var alternatives = text.split('||').map(function (s) { return s.trim(); }).filter(Boolean);
    var value = '';
    for (var i = 0; i < alternatives.length; i++) {
      var v = evalAlt(alternatives[i], ctx);
      if (v && String(v).trim()) { value = v; break; }
    }
    return value;
  }

  function evalAlt(part, ctx) {
    var p = String(part || '').trim();
    if (!p) return '';
    if (/\{\{/.test(p) && !isJsonPath(p) && p.indexOf('@') < 0) {
      return renderTpl(p, ctx, false);
    }
    var regexSuffix = '';
    var hi = p.indexOf('##');
    if (hi >= 0) { regexSuffix = p.slice(hi + 2); p = p.slice(0, hi); }

    var value = '';
    if (isJsonPath(p)) {
      value = scalarFromJson(jsonPath(ctx.json, p));
    } else if (/^[A-Za-z_$][\w$]*$/.test(p) && ctx.json && typeof ctx.json === 'object' && !Array.isArray(ctx.json)) {
      value = ctx.json[p] == null ? '' : String(ctx.json[p]);
    } else {
      var tokens = p.split('@').map(function (t) { return t.trim(); }).filter(Boolean);
      var accessor = 'text';
      while (tokens.length && ACCESSORS[tokens[tokens.length - 1]]) accessor = tokens.pop();
      if (tokens.length && tokens[0].toLowerCase() === 'css') tokens.shift();
      var nodes = ctx.rootNodes || [];
      for (var i = 0; i < tokens.length; i++) nodes = chainNodes(nodes, tokens[i]);
      value = extractNodes(nodes, accessor);
    }
    if (regexSuffix) value = applyRegex(value, regexSuffix);
    if (value && /\{\{/.test(value)) value = renderTpl(value, ctx, false);
    return value;
  }

  /* 规则串 → 节点数组（按 @ 分段走链，支持 || 备选） */
  function chainOf(rule, roots) {
    var p = String(rule == null ? '' : rule).trim();
    if (!p) return [];
    var hi = p.indexOf('##');
    if (hi >= 0) p = p.slice(0, hi);
    var alts = p.split('||');
    for (var a = 0; a < alts.length; a++) {
      var part = alts[a].trim();
      if (!part) continue;
      var tokens = part.split('@').map(function (t) { return t.trim(); }).filter(Boolean);
      while (tokens.length && ACCESSORS[tokens[tokens.length - 1]]) tokens.pop();
      if (tokens.length && tokens[0].toLowerCase() === 'css') tokens.shift();
      var nodes = roots || [];
      for (var i = 0; i < tokens.length && nodes.length; i++) nodes = chainNodes(nodes, tokens[i]);
      if (nodes.length) return nodes;
    }
    return [];
  }

  /* ───────── 单源操作 ───────── */
  function makeCtx(src, key, page, extra) {
    extra = extra || {};
    return {
      key: key || '', page: page || 1, baseUrl: baseOf(src.u),
      rootNodes: extra.rootNodes || [], json: extra.json || null
    };
  }

  function searchUrlOf(src, key, page) {
    var su = String(src.s || '');
    // 形如 url,{...} 的请求描述符暂不支持
    if (/^https?:\/\/[^,]+,\s*\{/.test(su)) return '';
    return renderTpl(su, makeCtx(src, key, page), true);
  }

  function searchSource(src, key, timeout) {
    var url = searchUrlOf(src, key, 1);
    if (!url) return Promise.reject(new Error('no search url'));
    var full = abs(url, baseOf(src.u));
    return fetchText(full, { timeout: timeout || 7000 }).then(function (res) {
      if (!res || res.status >= 400) throw new Error('http ' + (res && res.status));
      var body = res.text;
      var list = [];
      var r = src.r.s || {};
      var listRule = r.list || r.bookList || '';
      if (isJsonPath(listRule)) {
        var payload;
        try { payload = JSON.parse(body); } catch (e) { throw new Error('json'); }
        var arr = jsonPath(payload, listRule);
        var items = arr.length === 1 && Array.isArray(arr[0]) ? arr[0] : arr;
        for (var i = 0; i < items.length && i < 30; i++) {
          var obj = items[i];
          if (!obj || typeof obj !== 'object') continue;
          var ctxj = makeCtx(src, key, 1, { json: obj });
          var name = evaluate(r.name, ctxj);
          var burl = evaluate(r.bookUrl || '$', ctxj) || '';
          if (!name) continue;
          list.push({
            name: collapse(name),
            author: collapse(evaluate(r.author, ctxj)),
            intro: collapse(evaluate(r.intro, ctxj)).slice(0, 160),
            cover: abs(evaluate(r.coverUrl, ctxj), full),
            url: abs(burl, full)
          });
        }
      } else {
        var doc = parseDoc(body);
        var roots = [doc.documentElement || doc];
        var items2 = chainOf(listRule, roots);
        if (!items2.length) items2 = chainOf(listRule, [doc]);
        for (var j = 0; j < items2.length && j < 30; j++) {
          var ctx = makeCtx(src, key, 1, { rootNodes: [items2[j]] });
          var nm = collapse(evaluate(r.name, ctx));
          if (!nm) continue;
          var bu = evaluate(r.bookUrl, ctx);
          if (!bu) { var a0 = items2[j].querySelector ? items2[j].querySelector('a[href]') : null; if (a0) bu = a0.getAttribute('href') || ''; }
          list.push({
            name: nm,
            author: collapse(evaluate(r.author, ctx)),
            intro: collapse(evaluate(r.intro, ctx)).slice(0, 160),
            cover: abs(evaluate(r.coverUrl, ctx), full),
            url: abs(bu, full)
          });
        }
      }
      return list;
    });
  }

  function bookInfo(src, bookUrl, timeout) {
    var r = src.r.b || {};
    return fetchText(bookUrl, { timeout: timeout || 8000 }).then(function (res) {
      var doc = parseDoc(res.text);
      var ctx = makeCtx(src, '', 1, { rootNodes: [doc] });
      var out = {
        name: collapse(evaluate(r.name, ctx)),
        author: collapse(evaluate(r.author, ctx)),
        cover: abs(evaluate(r.coverUrl, ctx), bookUrl),
        intro: collapse(evaluate(r.intro, ctx)),
        kind: collapse(evaluate(r.kind, ctx)),
        lastChapter: collapse(evaluate(r.lastChapter, ctx)),
        status: collapse(evaluate(r.status, ctx)),
        tocUrl: abs(evaluate(r.tocUrl, ctx) || bookUrl, bookUrl)
      };
      return out;
    });
  }

  function chapterList(src, tocUrl, timeout) {
    var r = src.r.t || {};
    return fetchText(tocUrl, { timeout: timeout || 9000 }).then(function (res) {
      var seen0 = {}, out0 = [];
      if (isJsonPath(r.list)) {
        var payload = null;
        try { payload = JSON.parse(res.text); } catch (e) { return []; }
        var arr = jsonPath(payload, r.list);
        var items = arr.length === 1 && Array.isArray(arr[0]) ? arr[0] : arr;
        for (var q = 0; q < items.length; q++) {
          var obj = items[q];
          if (!obj || typeof obj !== 'object') continue;
          var cj = makeCtx(src, '', 1, { json: obj });
          var tj = collapse(evaluate(r.name, cj));
          var uj = abs(evaluate(r.url, cj), tocUrl);
          if (!tj || !uj) continue;
          var kj = uj + '|' + tj;
          if (seen0[kj]) continue;
          seen0[kj] = 1;
          out0.push({ t: tj, u: uj, i: out0.length });
        }
        return out0;
      }
      var doc = parseDoc(res.text);
      var nodes = chainOf(r.list, [doc.documentElement || doc]);
      if (!nodes.length) nodes = chainOf(r.list, [doc]);
      var out = [];
      var seen = {};
      for (var i = 0; i < nodes.length; i++) {
        var ctx = makeCtx(src, '', 1, { rootNodes: [nodes[i]] });
        var t = collapse(evaluate(r.name, ctx));
        var u = abs(evaluate(r.url, ctx), tocUrl);
        if (!t || !u) continue;
        var k = u + '|' + t;
        if (seen[k]) continue;
        seen[k] = 1;
        out.push({ t: t, u: u, i: out.length });
      }
      return out;
    });
  }

  function chapterContent(src, chapUrl, timeout) {
    var r = src.r.c || {};
    return fetchText(chapUrl, { timeout: timeout || 9000 }).then(function (res) {
      var body = res.text;
      var doc = parseDoc(body);
      var nodes = chainOf(r.content, [doc.documentElement || doc]);
      if (!nodes.length) nodes = chainOf(r.content, [doc]);
      var text = '';
      if (nodes.length) {
        var acc = ACCESSORS[String(r.content).split('@').pop()] ? String(r.content).split('@').pop() : 'text';
        if (acc === 'html' || acc === 'text') {
          var buf = '';
          for (var i = 0; i < nodes.length; i++) {
            var n = nodes[i];
            var seg = n.innerHTML || '';
            seg = seg.replace(/<br\s*\/?>/gi, '\n').replace(/<\/(p|div)>/gi, '\n');
            buf += seg + '\n';
          }
          text = buf.replace(/<[^>]+>/g, '');
        } else {
          text = extractNodes(nodes, acc);
        }
      }
      text = String(text)
        .replace(/&nbsp;/gi, ' ').replace(/&#160;/g, ' ').replace(/&amp;/gi, '&')
        .replace(/&lt;/gi, '<').replace(/&gt;/gi, '>').replace(/&quot;/gi, '"').replace(/&#39;/g, "'")
        .replace(/&mdash;/gi, '—').replace(/&ldquo;/gi, '“').replace(/&rdquo;/gi, '”')
        .replace(/\u00a0/g, ' ')
        .replace(/[ \t\u3000]+/g, ' ')
        .replace(/\n{3,}/g, '\n\n');
      var junk = /(最新网址|请记住|记住本站|本站域名|手机版阅读|一秒记住|章节错误|求收藏|求推荐票|www\.|https?:\/\/|笔趣阁|顶点小说|天才一秒)/i;
      var paras = text.split(/\n+/).map(function (s) { return s.trim(); })
        .filter(function (s) { return s.length > 0; })
        .filter(function (s) { return !(s.length < 60 && junk.test(s)); });
      return { paras: paras, title: collapse((doc.querySelector('title') || {}).textContent || '') };
    });
  }

  window.LEGADO = {
    searchSource: searchSource,
    bookInfo: bookInfo,
    chapterList: chapterList,
    chapterContent: chapterContent,
    evaluate: evaluate,
    renderTpl: renderTpl,
    parseDoc: parseDoc,
    collapse: collapse
  };
})();
