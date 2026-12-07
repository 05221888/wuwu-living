/* 大肥猪 · 书房 JS 书源兼容层
   目标：让「阅读」App 的 @js / <js> 规则在浏览器里跑起来，至少覆盖
   搜索地址、书名/作者/目录/正文里用到的常见 java.* / source.* API。

   约定：
   - 规则里的 JS 是同步语义（java.ajax 立即返回），这里通过 DFZ.httpSync
     走 JS 桥做同步 HTTP：阻塞的是 JS 线程，UI 线程不受影响。
   - 拿不到 DFZ（比如桌面浏览器调试）就退化成空实现，不抛到调用方。
   - 不做沙箱：书源是用户自己导入的，和阅读 App 的信任级别一致。 */
(function () {
  if (window.LEGADO_JS) return;

  var ERR = '\u0001ERR:';
  var mem = {};          // java.put/get 的会话内存
  var varPrefix = 'dfz_bk_var:';
  var cookiePrefix = 'dfz_bk_ck:';
  var cachePrefix = 'dfz_bk_cache:';

  function lsGet(k) { try { return localStorage.getItem(k); } catch (e) { return null; } }
  function lsSet(k, v) { try { localStorage.setItem(k, v); } catch (e) { } }
  function lsDel(k) { try { localStorage.removeItem(k); } catch (e) { } }

  function utf8ToB64(s) {
    s = unescape(encodeURIComponent(String(s == null ? '' : s)));
    return btoa(s);
  }
  function b64ToUtf8(b) {
    try { return decodeURIComponent(escape(atob(String(b || '').replace(/\s+/g, '')))); }
    catch (e) { return ''; }
  }
  function bytesToUtf8(arr) {
    var s = '';
    for (var i = 0; i < arr.length; i++) s += '%' + ('0' + (arr[i] & 0xff).toString(16)).slice(-2);
    try { return decodeURIComponent(s); } catch (e) { return ''; }
  }

  function pad(n) { return (n < 10 ? '0' : '') + n; }
  function timeFormat(ts, fmt) {
    var d = new Date(Number(ts) || Date.now());
    var map = {
      yyyy: d.getFullYear(), MM: pad(d.getMonth() + 1), dd: pad(d.getDate()),
      HH: pad(d.getHours()), mm: pad(d.getMinutes()), ss: pad(d.getSeconds())
    };
    var f = fmt || 'yyyy/MM/dd HH:mm';
    return String(f).replace(/yyyy|MM|dd|HH|mm|ss/g, function (k) { return map[k]; });
  }

  /* ── JSONPath：支持 $.a.b / $..a / [*] / [0] ── */
  function jsonPath(root, path) {
    var p = String(path == null ? '' : path).trim();
    if (!p) return [];
    p = p.replace(/^\$/, '');
    var segs = [], re = /\.\.([\w$]+)|\.([\w$]+)|\[(\d+|\*|'[^']*'|"[^"]*")\]/g, m;
    while ((m = re.exec(p))) {
      if (m[1]) segs.push({ t: 'deep', k: m[1] });
      else if (m[2]) segs.push({ t: 'key', k: m[2] });
      else {
        var x = m[3];
        if (x === '*') segs.push({ t: 'wild' });
        else if (/^\d+$/.test(x)) segs.push({ t: 'idx', i: +x });
        else segs.push({ t: 'key', k: x.replace(/^['"]|['"]$/g, '') });
      }
    }
    var cur = [root];
    for (var i = 0; i < segs.length; i++) {
      var s = segs[i], nx = [];
      for (var j = 0; j < cur.length; j++) {
        var it = cur[j];
        if (it == null) continue;
        if (s.t === 'key') { if (typeof it === 'object' && s.k in it) nx.push(it[s.k]); }
        else if (s.t === 'idx') { if (Array.isArray(it) && it[s.i] != null) nx.push(it[s.i]); }
        else if (s.t === 'wild') {
          if (Array.isArray(it)) nx = nx.concat(it);
          else if (typeof it === 'object') nx = nx.concat(Object.keys(it).map(function (k) { return it[k]; }));
        } else if (s.t === 'deep') {
          (function dig(o) {
            if (o == null || typeof o !== 'object') return;
            if (Array.isArray(o)) { o.forEach(dig); return; }
            if (s.k in o) nx.push(o[s.k]);
            Object.keys(o).forEach(function (k) { dig(o[k]); });
          })(it);
        }
      }
      cur = nx;
    }
    return cur;
  }

  function firstString(path, obj) {
    var a = jsonPath(obj, path);
    for (var i = 0; i < a.length; i++) {
      var v = a[i];
      if (v == null || typeof v === 'object') continue;
      var s = String(v).trim();
      if (s) return s;
    }
    return '';
  }

  /* ── 请求描述符：url,{"method":"POST","body":"...","headers":{...}} ── */
  function splitReq(raw) {
    var s = String(raw == null ? '' : raw).trim();
    var m = s.match(/^(.*?),\s*(\{[\s\S]*\})\s*$/);
    if (m) {
      try {
        var opt = JSON.parse(m[2]);
        return { url: m[1].trim(), opt: opt || {} };
      } catch (e) { }
    }
    return { url: s, opt: {} };
  }

  function httpSync(url, method, body, headers, timeout) {    var b = window.DFZ;
    if (!b || !b.httpSync) throw new Error('no bridge');
    var txt = b.httpSync(url, method || 'GET', body == null ? '' : String(body),
      JSON.stringify(headers || {}), timeout || 8000);
    txt = String(txt == null ? '' : txt);
    if (txt.indexOf(ERR) === 0) throw new Error(txt.slice(ERR.length));
    return txt;
  }

  /* 带响应头的请求：Legado 的 java.get()/java.post() 返回响应对象而不是纯文本 */
  function httpSyncEx(url, method, body, headers, timeout) {
    var b = window.DFZ;
    if (!b || !b.httpSyncEx) return null;
    var raw = String(b.httpSyncEx(url, method || 'GET', body == null ? '' : String(body),
      JSON.stringify(headers || {}), timeout || 8000) || '');
    if (raw.indexOf(ERR) === 0) throw new Error(raw.slice(ERR.length));
    return JSON.parse(raw);
  }

  function respOf(o) {
    o = o || {};
    var body = o.body == null ? '' : String(o.body);
    var hd = o.headers || {};
    function pick(n) {
      var want = String(n || '').toLowerCase();
      for (var k in hd) if (Object.prototype.hasOwnProperty.call(hd, k) && k.toLowerCase() === want) return hd[k];
      return null;
    }
    return {
      code: function () { return o.code || 0; },
      body: function () { return body; },
      header: function (n) { return pick(n); },
      headers: function () { return hd; },
      string: function () { return body; },
      toString: function () { return body; }
    };
  }

  function ajax(rawUrl, extra) {
    var r = splitReq(rawUrl);
    var o = r.opt || {};
    var hd = {};
    try { Object.assign(hd, o.headers || {}); } catch (e) { }
    if (extra && typeof extra === 'object') {
      Object.keys(extra).forEach(function (k) { if (k !== 'headers') o[k] = extra[k]; });
      try { Object.assign(hd, extra.headers || {}); } catch (e) { }
    }
    return httpSync(r.url, o.method || o.type || 'GET', o.body, hd, Number(o.timeout) || 8000);
  }

  /* ── 每本书源的变量 / cookie / 缓存 ── */
  function makeSource(src) {
    var key = String(src.u || src.n || '');
    return {
      key: key,
      bookSourceUrl: key,
      bookSourceName: src.n || '',
      header: src.h || '',
      getKey: function () { return key; },
      getName: function () { return src.n || ''; },
      getVariable: function () { return lsGet(varPrefix + key) || ''; },
      setVariable: function (v) { lsSet(varPrefix + key, v == null ? '' : String(v)); },
      getHeaderMap: function () {
        try { return JSON.parse(src.h || '{}'); } catch (e) { return {}; }
      }
    };
  }

  function makeCookie(src) {
    var key = cookiePrefix + String(src.u || '');
    return {
      getCookie: function () { return lsGet(key) || ''; },
      setCookie: function (u, c) { if (c != null) lsSet(key, String(c)); },
      removeCookie: function () { lsDel(key); return ''; }
    };
  }

  function makeCache() {
    return {
      get: function (k) { try { var v = lsGet(cachePrefix + k); return v == null ? '' : JSON.parse(v); } catch (e) { return ''; } },
      put: function (k, v) { try { lsSet(cachePrefix + k, JSON.stringify(v)); } catch (e) { } },
      delete: function (k) { lsDel(cachePrefix + k); }
    };
  }

  function makeJava(src) {
    var srcKey = String(src.u || '');
    var defHeaders = {};
    try { defHeaders = JSON.parse(src.h || '{}') || {}; } catch (e) { defHeaders = {}; }
    function withDefHeaders(h) {
      var o = {};
      Object.keys(defHeaders).forEach(function (k) { o[k] = defHeaders[k]; });
      if (h && typeof h === 'object') Object.keys(h).forEach(function (k) { o[k] = h[k]; });
      return o;
    }
    return {
      ajax: function (u, opt) {
        var o = {};
        if (opt && typeof opt === 'object') Object.keys(opt).forEach(function (k) { o[k] = opt[k]; });
        o.headers = withDefHeaders(o.headers);
        return ajax(u, o);
      },
      post: function (u, body, headers) {
        return respOf(httpSyncEx(u, 'POST', body, withDefHeaders(headers), 8000));
      },
      get: function (u, headers) {
        if (/^https?:\/\//i.test(String(u || ''))) {
          return respOf(httpSyncEx(u, 'GET', '', withDefHeaders(headers), 8000));
        }
        return mem[u];   // 非 URL 时当内存缓存用
      },
      importScript: function (u) { return ajax(u); },
      base64Encode: function (s) { return utf8ToB64(s); },
      base64Decode: function (s) { return b64ToUtf8(s); },
      md5Encode: function (s) { return window.DFZ && DFZ.md5 ? DFZ.md5(String(s)) : ''; },
      md5Encode16: function (s) {
        var h = window.DFZ && DFZ.md5 ? DFZ.md5(String(s)) : '';
        return h ? h.slice(8, 24) : '';
      },
      hexEncodeToString: function (s) {
        var b = utf8ToB64(s);
        var raw = atob(b), out = '';
        for (var i = 0; i < raw.length; i++) out += ('0' + raw.charCodeAt(i).toString(16)).slice(-2);
        return out;
      },
      hexDecodeToString: function (hex) {
        var h = String(hex || '').replace(/[^0-9a-fA-F]/g, '');
        if (h.length % 2) h = '0' + h;
        var arr = [];
        for (var i = 0; i < h.length; i += 2) arr.push(parseInt(h.substr(i, 2), 16));
        return bytesToUtf8(arr);
      },
      strToBytes: function (s) {
        var b = utf8ToB64(s), raw = atob(b), a = [];
        for (var i = 0; i < raw.length; i++) a.push(raw.charCodeAt(i));
        return a;
      },
      bytesToStr: function (a) { return bytesToUtf8(a || []); },
      timeFormat: function (ts, fmt) { return timeFormat(ts, fmt); },
      log: function () { try { console.log.apply(console, ['[书源]'].concat([].slice.call(arguments))); } catch (e) { } },
      toast: function () { },
      put: function (k, v) { mem[k] = v; },
      getString: function (path, obj) { return firstString(path, obj); },
      randomUUID: function () {
        return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, function (c) {
          var r = Math.random() * 16 | 0;
          return (c === 'x' ? r : (r & 3 | 8)).toString(16);
        });
      },
      encodeURI: function (s) { return encodeURIComponent(s); },
      importScriptFromCache: function () { return ''; },
      getCookie: function (u) { return makeCookie(src).getCookie(u); },
      setCookie: function (u, c) { makeCookie(src).setCookie(u, c); }
    };
  }

  /* org.jsoup 的最小影子：只够让「取 etag 失败就走兜底」的源不崩 */
  /* org.jsoup 最小影子：只覆盖书源里常见的 parse/select/attr/text/html */
  function wrapEl(el) {
    return {
      el: el,
      text: function () { return el.textContent || ''; },
      html: function () { return el.innerHTML || ''; },
      attr: function (n) { return el.getAttribute(n) || ''; },
      select: function (css) { return wrapAll(el.querySelectorAll(css)); },
      size: function () { return 1; },
      toString: function () { return el.outerHTML || ''; }
    };
  }

  function wrapAll(list) {
    var a = [];
    for (var i = 0; i < list.length; i++) a.push(wrapEl(list[i]));
    a.text = function () { return a.map(function (x) { return x.text(); }).join(''); };
    a.html = function () { return a.map(function (x) { return x.html(); }).join(''); };
    a.attr = function (n) { return a.length ? a[0].attr(n) : ''; };
    a.size = function () { return a.length; };
    a.select = function (css) {
      var out = [];
      for (var i = 0; i < a.length; i++) out = out.concat(a[i].select(css));
      return wrapAll(out.map(function (x) { return x.el; }));
    };
    return a;
  }

  function parseHtml(html) {
    var doc = new DOMParser().parseFromString(String(html || ''), 'text/html');
    return {
      select: function (css) { return wrapAll(doc.querySelectorAll(css)); },
      text: function () { return doc.body ? doc.body.textContent : ''; },
      html: function () { return doc.documentElement ? doc.documentElement.outerHTML : ''; },
      body: function () { return wrapEl(doc.body || doc.documentElement); },
      toString: function () { return doc.documentElement ? doc.documentElement.outerHTML : ''; }
    };
  }

  var org = {
    jsoup: {
      Jsoup: {
        parse: function (html) { return parseHtml(html); },
        connect: function (u) {
          var chain = {
            url: function () { return chain; },
            method: function () { return chain; },
            header: function () { return chain; },
            cookie: function () { return chain; },
            data: function () { return chain; },
            requestBody: function () { return chain; },
            ignoreContentType: function () { return chain; },
            ignoreHttpErrors: function () { return chain; },
            timeout: function () { return chain; },
            userAgent: function () { return chain; },
            get: function () { return parseHtml(httpSync(u, 'GET', '', {}, 8000)); },
            post: function () { return parseHtml(httpSync(u, 'POST', '', {}, 8000)); },
            execute: function () {
              return { headers: function () { return { get: function () { return null; } }; } };
            }
          };
          return chain;
        }
      },
      Connection: { Method: { HEAD: 'HEAD', GET: 'GET', POST: 'POST' } }
    }
  };

  /* ── 规则识别与求值 ── */
  function isJs(rule) {
    var s = String(rule == null ? '' : rule);
    return s.indexOf('<js>') >= 0 || /(^|\n)\s*@js:/.test(s) || /^\s*@js:/.test(s);
  }

  function split(rule) {
    var s = String(rule == null ? '' : rule);
    var i = s.indexOf('<js>');
    if (i >= 0) {
      var j = s.lastIndexOf('</js>');
      return {
        head: s.slice(0, i).trim(),
        body: s.slice(i + 4, j > i ? j : s.length)
      };
    }
    var m = s.match(/(^|\n)([ \t]*@js:)/);
    if (m) {
      var pos = m.index + m[1].length;
      return {
        head: s.slice(0, m.index).trim(),
        body: s.slice(pos + 4)
      };
    }
    return { head: '', body: s };
  }

  /* Legado 的 JS 是「最后一行表达式的值就是结果」，Function 里必须显式 return。
     只动最后一行，且跳过明显是语句的行，避免把赋值/块当返回值。 */
  /* 单行多语句（@js:var a=..; var b=..; expr）没有换行，按顶层分号切出最后一段 */
  function tailReturn(body) {
    body = String(body || '').replace(/[\s;]+$/, '');
    var depth = 0, q = null, last = -1;
    for (var i = 0; i < body.length; i++) {
      var c = body.charAt(i);
      if (q) {
        if (c === '\\') { i++; continue; }
        if (c === q) q = null;
        continue;
      }
      if (c === '"' || c === "'" || c === '`') { q = c; continue; }
      if (c === '{' || c === '(' || c === '[') depth++;
      else if (c === '}' || c === ')' || c === ']') depth--;
      else if (c === ';' && depth === 0) last = i;
    }
    if (last < 0) return null;
    var expr = body.slice(last + 1).trim();
    if (!expr) return null;
    if (/^(return\b|var\b|let\b|const\b|if\b|for\b|while\b|switch\b|try\b|throw\b|function\b)/.test(expr)) return null;
    return body.slice(0, last + 1) + '\nreturn (' + expr.replace(/;\s*$/, '') + ');';
  }

  function withImplicitReturn(body) {
    body = String(body || '');
    if (body.indexOf('\n') < 0) {
      var one = tailReturn(body);
      if (one != null) return one;
    }
    var lines = body.split('\n');
    for (var i = lines.length - 1; i >= 0; i--) {
      var t = lines[i].trim();
      if (!t || t.indexOf('//') === 0) continue;
      if (/^(return\b|var\b|let\b|const\b|if\b|for\b|while\b|switch\b|try\b|throw\b|function\b|\}|\{)/.test(t)) return body;
      if (/^[\w$]+\s*=[^=]/.test(t)) return body;   // 赋值语句，别当返回值
      if (/[{}]\s*$/.test(t)) return body;           // 对象/代码块结尾
      var expr = t.replace(/;\s*$/, '');
      lines[i] = lines[i].replace(t, 'return (' + expr + ');');
      return lines.join('\n');
    }
    return body;
  }

  function evalJs(src, rule, ctx) {
    var parts = split(rule);
    ctx = ctx || {};
    var result = ctx.result;
    // 前缀规则先求值，JS 里拿 result 继续加工
    if (parts.head && typeof ctx.headEval === 'function') {
      try { result = ctx.headEval(parts.head); } catch (e) { }
    }
    var lib = String(src.jl || '');
    var bodyCode = withImplicitReturn(parts.body);

    function run(withLib) {
      var body = (withLib ? (lib ? lib + '\n;\n' : '') : '') + '\n' + bodyCode;
      var fn = new Function('result', 'baseUrl', 'key', 'page', 'book', 'source', 'cookie', 'cache', 'java', 'org', 'src', body);
      return fn(
        result,
        ctx.baseUrl || String(src.u || ''),
        ctx.key || '',
        ctx.page || 1,
        ctx.book || {},
        makeSource(src),
        makeCookie(src),
        makeCache(),
        makeJava(src),
        org,
        src
      );
    }
    var out;
    try {
      out = run(true);
    } catch (e) {
      if (lib) { try { out = run(false); } catch (e2) { throw e; } }
      else throw e;
    }
    return out === undefined ? result : out;
  }

  /* data: URL 解出文本（阅读里常用 data:;base64,xxx,{"type":"..."} 做中转） */
  function dataText(u) {
    var s = String(u || '').slice(5);
    var m = s.match(/^(.*?),\s*\{[\s\S]*\}$/);
    if (m) s = m[1];
    var comma = s.indexOf(',');
    if (comma < 0) return '';
    var meta = s.slice(0, comma), payload = s.slice(comma + 1);
    if (/;base64/i.test(meta)) return b64ToUtf8(payload);
    try { return decodeURIComponent(payload); } catch (e) { return payload; }
  }

  function isData(u) { return /^data:/i.test(String(u || '')); }

  window.LEGADO_JS = {
    isJs: isJs,
    split: split,
    eval: evalJs,
    dataText: dataText,
    isData: isData,
    splitReq: splitReq,
    jsonPath: jsonPath,
    firstString: firstString
  };
})();
