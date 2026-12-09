/* dfz-polyfill: fill in APIs that Chrome < 86 lacks. Runs before any module. */
(function () {
  var dp = Object.defineProperty;
  function def(obj, name, fn) {
    try { dp(obj, name, { configurable: true, writable: true, value: fn }); } catch (e) { }
  }
  function emit(msg) { try { console.log("DFZERR " + msg); } catch (e) { } }

  window.addEventListener("error", function (e) {
    var t = e && e.target;
    if (t && t.tagName) { emit("resource " + t.tagName + " " + (t.src || t.href || "") + " :: " + (e.message || "")); return; }
    emit((e && e.filename ? e.filename : "?") + ":" + (e && e.lineno) + ":" + (e && e.colno) + " | " + (e && e.message));
  }, true);
  window.addEventListener("unhandledrejection", function (e) {
    var r = e && e.reason;
    emit("promise " + (r && r.stack ? String(r.stack).split("\n").slice(0, 3).join(" / ") : String(r)));
  });

  if (!Object.hasOwn) def(Object, "hasOwn", function (o, k) { return Object.prototype.hasOwnProperty.call(o, k); });
  if (!Object.fromEntries) def(Object, "fromEntries", function (it) {
    var r = {}, a = Array.from(it);
    for (var i = 0; i < a.length; i++) { r[a[i][0]] = a[i][1]; }
    return r;
  });
  if (!Object.groupBy) def(Object, "groupBy", function (it, fn) {
    var r = Object.create(null), a = Array.from(it);
    for (var i = 0; i < a.length; i++) { var k = fn(a[i], i); (r[k] || (r[k] = [])).push(a[i]); }
    return r;
  });
  var atFn = function (n) {
    n = Math.trunc(n) || 0;
    if (n < 0) n += this.length;
    return n < 0 || n >= this.length ? undefined : this[n];
  };
  if (!Array.prototype.at) def(Array.prototype, "at", atFn);
  if (!String.prototype.at) def(String.prototype, "at", atFn);
  if (!Array.prototype.findLast) def(Array.prototype, "findLast", function (fn, t) {
    for (var i = this.length - 1; i >= 0; i--) { if (fn.call(t, this[i], i, this)) return this[i]; }
  });
  if (!Array.prototype.findLastIndex) def(Array.prototype, "findLastIndex", function (fn, t) {
    for (var i = this.length - 1; i >= 0; i--) { if (fn.call(t, this[i], i, this)) return i; }
    return -1;
  });
  if (!String.prototype.replaceAll) def(String.prototype, "replaceAll", function (p, r) {
    if (p instanceof RegExp) return this.replace(p, r);
    var s = String(this), needle = String(p);
    if (needle === "") return s;
    var out = "", idx = 0, hit;
    while ((hit = s.indexOf(needle, idx)) !== -1) {
      out += s.slice(idx, hit) + (typeof r === "function" ? r(needle, hit, s) : r);
      idx = hit + needle.length;
    }
    return out + s.slice(idx);
  });
  if (!Element.prototype.replaceChildren) def(Element.prototype, "replaceChildren", function () {
    while (this.firstChild) this.removeChild(this.firstChild);
    for (var i = 0; i < arguments.length; i++) {
      var a = arguments[i];
      this.appendChild(a && a.nodeType ? a : document.createTextNode(String(a)));
    }
  });
  if (!Promise.any) def(Promise, "any", function (ps) {
    return new Promise(function (res, rej) {
      var arr = Array.from(ps), errs = [], n = 0;
      if (!arr.length) { var e0 = new Error("All promises were rejected"); e0.name = "AggregateError"; e0.errors = []; return rej(e0); }
      arr.forEach(function (p, i) {
        Promise.resolve(p).then(res, function (er) {
          errs[i] = er;
          if (++n === arr.length) {
            var e1 = new Error("All promises were rejected");
            e1.name = "AggregateError";
            e1.errors = errs;
            rej(e1);
          }
        });
      });
    });
  });
  if (!AbortSignal.timeout) AbortSignal.timeout = function (ms) {
    var c = new AbortController();
    setTimeout(function () { c.abort(); }, ms);
    return c.signal;
  };
  // Chrome 83: AbortSignal 没有 reason / throwIfAborted（Chrome 100+ 才有）。
  // dsh 的连接建立代码第一行就是 signal.throwIfAborted()，缺了它整个流连一帧都发不出去。
  if (!("reason" in AbortSignal.prototype)) {
    var _nativeAbort = AbortController.prototype.abort;
    AbortController.prototype.abort = function (reason) {
      try {
        if (this.signal && this.signal._dfzReason === undefined) {
          this.signal._dfzReason = reason === undefined
            ? new DOMException("signal is aborted without reason", "AbortError")
            : reason;
        }
      } catch (e) { }
      return _nativeAbort.apply(this, arguments);
    };
    try {
      dp(AbortSignal.prototype, "reason", { configurable: true, get: function () { return this._dfzReason; } });
    } catch (e) { }
  }
  if (!AbortSignal.prototype.throwIfAborted) {
    def(AbortSignal.prototype, "throwIfAborted", function () {
      if (this.aborted) {
        var r = this.reason;
        if (r === undefined) r = new DOMException("The operation was aborted.", "AbortError");
        throw r;
      }
    });
  }
  if (!AbortSignal.any) AbortSignal.any = function (sigs) {
    var c = new AbortController();
    sigs.forEach(function (s) {
      if (s.aborted) c.abort(s.reason);
      else s.addEventListener("abort", function () { c.abort(s.reason); }, { once: true });
    });
    return c.signal;
  };
  if (!crypto.randomUUID) {
    var uuid = function () {
      var b = new Uint8Array(16);
      crypto.getRandomValues(b);
      b[6] = (b[6] & 15) | 64;
      b[8] = (b[8] & 63) | 128;
      var h = "";
      for (var i = 0; i < 16; i++) h += (b[i] + 256).toString(16).slice(1);
      return h.slice(0, 8) + "-" + h.slice(8, 12) + "-" + h.slice(12, 16) + "-" + h.slice(16, 20) + "-" + h.slice(20);
    };
    def(crypto, "randomUUID", uuid);
  }
  if (!Promise.withResolvers) def(Promise, "withResolvers", function () {
    var resolve, reject;
    var p = new Promise(function (a, b) { resolve = a; reject = b; });
    return { promise: p, resolve: resolve, reject: reject };
  });
  if (![].toSorted) def(Array.prototype, "toSorted", function (cmp) { return Array.prototype.slice.call(this).sort(cmp); });
  if (![].toReversed) def(Array.prototype, "toReversed", function () { return Array.prototype.slice.call(this).reverse(); });
  if (![].toSpliced) def(Array.prototype, "toSpliced", function () {
    var a = Array.prototype.slice.call(this);
    a.splice.apply(a, arguments);
    return a;
  });
  if (![].with) def(Array.prototype, "with", function (i, v) {
    var a = Array.prototype.slice.call(this);
    i = Math.trunc(i) || 0;
    if (i < 0) i += a.length;
    a[i] = v;
    return a;
  });
  if (!window.structuredClone) window.structuredClone = function (v) {
    return v === undefined ? v : JSON.parse(JSON.stringify(v));
  };
  if (!window.WeakRef) {
    var wrMap = new Map(), wrId = 0;
    window.WeakRef = function (o) { this.__k = ++wrId; wrMap.set(this.__k, o); };
    window.WeakRef.prototype.deref = function () { return wrMap.get(this.__k); };
    window.FinalizationRegistry = function () { };
    window.FinalizationRegistry.prototype.register = function () { };
    window.FinalizationRegistry.prototype.unregister = function () { };
  }
  if (!window.queueMicrotask) window.queueMicrotask = function (fn) { Promise.resolve().then(fn); };
  if (!window.requestIdleCallback) window.requestIdleCallback = function (fn) {
    return setTimeout(function () { fn({ didTimeout: false, timeRemaining: function () { return 16; } }); }, 1);
  };
  if (!window.cancelIdleCallback) window.cancelIdleCallback = function (id) { clearTimeout(id); };
  if (!window.Intl || !Intl.Segmenter) {
    var Seg = function (locale, opts) { this.opts = opts || {}; };
    Seg.prototype.segment = function (str) {
      var arr = String(str).split(""), i = 0;
      return { iterator: function () { return this; }, next: function () { return i < arr.length ? { value: { segment: arr[i], index: i++ }, done: false } : { value: undefined, done: true }; } };
    };
    if (!window.Intl) window.Intl = {};
    Intl.Segmenter = Seg;
  }

  // ---- Chrome 83 缺 URL.canParse / URL.parse（Chrome 120 / 126 才有）----
  // dsh 的会话消息渲染（slot conversation.chat.node）用它识别正文里的链接。
  // 缺了它 → 抛 TypeError → 整个消息卡片被 React 错误边界吞掉，
  // 表现就是「模型答完了、用量也记了，但界面一个字都不显示」。
  if (!URL.canParse) def(URL, "canParse", function (u, b) {
    try { new URL(String(u), b === undefined ? undefined : String(b)); return true; } catch (e) { return false; }
  });
  if (!URL.parse) def(URL, "parse", function (u, b) {
    try { return new URL(String(u), b === undefined ? undefined : String(b)); } catch (e) { return null; }
  });

  // ---- Chrome 83 缺 Set 的集合运算（Chrome 122+）----
  try {
    var sp = Set.prototype;
    if (!sp.union) def(sp, "union", function (o) { var r = new Set(this); o.forEach(function (v) { r.add(v); }); return r; });
    if (!sp.intersection) def(sp, "intersection", function (o) { var r = new Set(), s = this; o.forEach(function (v) { if (s.has(v)) r.add(v); }); return r; });
    if (!sp.difference) def(sp, "difference", function (o) { var r = new Set(this); o.forEach(function (v) { r.delete(v); }); return r; });
    if (!sp.symmetricDifference) def(sp, "symmetricDifference", function (o) { var r = new Set(this), s = this; o.forEach(function (v) { if (s.has(v)) r.delete(v); else r.add(v); }); return r; });
    if (!sp.isSubsetOf) def(sp, "isSubsetOf", function (o) { var s = this, ok = true; s.forEach(function (v) { if (!o.has(v)) ok = false; }); return ok; });
    if (!sp.isSupersetOf) def(sp, "isSupersetOf", function (o) { var s = this, ok = true; o.forEach(function (v) { if (!s.has(v)) ok = false; }); return ok; });
    if (!sp.isDisjointFrom) def(sp, "isDisjointFrom", function (o) { var s = this, ok = true; o.forEach(function (v) { if (s.has(v)) ok = false; }); return ok; });
  } catch (e) { }
  if (!String.prototype.toWellFormed) def(String.prototype, "toWellFormed", function () { return String(this); });
  if (!String.prototype.isWellFormed) def(String.prototype, "isWellFormed", function () { return true; });

  // ---- Chrome 83 不支持 Selectors-4 的复合 :not（如 :not([hidden] *)）----
  // dsh 的 ChatViewport.capturePosition 拿它算滚动锚点，SyntaxError 会打断整轮布局。
  // 兜底：语法错误时把 :not() 里带组合符的条件剔掉再试一次。
  try {
    var degradeSel = function (sel) {
      var out = String(sel), guard = 0;
      while (guard++ < 30) {
        var m = out.match(/:not\((?:[^()]|\([^()]*\))*\)/);
        if (!m) break;
        var inner = m[0].slice(5, -1);
        if (/[\s>,+~]/.test(inner.trim()) || inner.indexOf(",") >= 0) out = out.replace(m[0], "");
        else break;
      }
      out = out.replace(/\s{2,}/g, " ").trim();
      return out || "*";
    };
    var wrapQSA = function (proto) {
      var orig = proto.querySelectorAll;
      def(proto, "querySelectorAll", function (sel) {
        try { return orig.call(this, sel); } catch (e) {
          if (!(e && (e.name === "SyntaxError" || e instanceof DOMException))) throw e;
          try { return orig.call(this, degradeSel(sel)); } catch (e2) { throw e; }
        }
      });
    };
    wrapQSA(Document.prototype);
    wrapQSA(Element.prototype);
  } catch (e) { }

  // 诊断用：把 WebSocket 的生命周期打出来，定位 dsh client 为什么一帧都不发
  try {
    var _WS = window.WebSocket;
    function WSProxy(url, proto) {
      var ws = proto === undefined ? new _WS(url) : new _WS(url, proto);
      ws.addEventListener("error", function () { try { console.log("DFZWS error"); } catch (e) { } });
      ws.addEventListener("close", function (e) { try { console.log("DFZWS close " + e.code + " " + e.reason); } catch (e2) { } });
      var send = ws.send;
      ws.send = function (d) {
        try { return send.call(ws, d); } catch (e3) { try { console.log("DFZWS send err " + e3); } catch (e4) { } throw e3; }
      };
      return ws;
    }
    WSProxy.prototype = _WS.prototype;
    WSProxy.CONNECTING = 0; WSProxy.OPEN = 1; WSProxy.CLOSING = 2; WSProxy.CLOSED = 3;
    window.WebSocket = WSProxy;
  } catch (e) { }

  // ---- dsh 浮层兜底（Chrome 83 不认 100dvh，弹窗会被排到视口下方） ----
  try {
    var fixCss = document.createElement("style");
    fixCss.textContent = ".dfz-fixed{position:fixed!important;left:50%!important;top:50%!important;transform:translate(-50%,-50%)!important;width:92vw!important;max-width:720px!important;max-height:86vh!important;height:auto!important;z-index:2147483000!important;overflow:auto!important;}" + ".dfz-fixed [class*=\"_row\"]{flex-wrap:wrap!important;}" + ".dfz-fixed [class*=\"_rowText\"]{flex:0 0 auto!important;min-width:110px!important;}"
      + ".dfz-fixed[class*=\"_panel\"]{display:flex!important;flex-direction:column!important;height:86vh!important;max-height:86vh!important;}"
      + ".dfz-fixed[class*=\"_panel\"]>*{min-width:0!important;}"
      + ".dfz-fixed [class$=\"_navTitle\"]{display:block!important;padding:10px 12px 2px!important;font-size:15px!important;font-weight:600!important;}"
      + ".dfz-fixed [class$=\"_nav\"]{width:100%!important;min-width:0!important;flex:0 0 auto!important;padding:2px 6px 6px!important;border-right:none!important;}"
      + ".dfz-fixed [class$=\"_navList\"]{flex-direction:row!important;flex-wrap:nowrap!important;overflow-x:auto!important;width:100%!important;}"
      + ".dfz-fixed [class$=\"_navCell\"]{flex:0 0 auto!important;width:auto!important;white-space:nowrap!important;padding:0 8px!important;}"
      + ".dfz-fixed [class$=\"_navCell\"] span{font-size:13px!important;white-space:nowrap!important;flex:0 0 auto!important;}"
      + ".dfz-fixed [class$=\"_header\"]{flex:0 0 auto!important;padding:0 6px 4px!important;}"
      + ".dfz-fixed [class$=\"_options\"]{flex:1 1 0!important;width:auto!important;min-width:0!important;max-width:100%!important;overflow-x:hidden!important;overscroll-behavior:contain!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]{display:grid!important;grid-template-columns:24px minmax(0,1fr) 24px 24px 24px!important;grid-template-rows:auto auto!important;column-gap:4px!important;row-gap:4px!important;width:100%!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]>*:nth-child(1){grid-row:1/3!important;grid-column:1!important;align-self:center!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]>*:nth-child(2){grid-row:1!important;grid-column:2/6!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]>*:nth-child(3){grid-row:2!important;grid-column:4!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]>*:nth-child(4){grid-row:2!important;grid-column:5!important;}"
      + ".dfz-fixed [class*=\"_modelRow\"]>*:nth-child(5){grid-row:2!important;grid-column:2/4!important;}"
      + ".dfz-fixed [class*=\"_modelField\"]{min-width:0!important;width:auto!important;margin:0!important;overflow:hidden!important;}"
      + ".dfz-fixed [class*=\"_modelField\"] input{width:100%!important;min-width:0!important;}"
      + ".dfz-fixed [class*=\"_cards\"]{grid-template-columns:minmax(0,1fr)!important;}"
      + ".dfz-fixed [class*=\"_cardContent\"]{min-width:0!important;}"
      + ".dfz-fixed [class*=\"_cardIdentity\"]{max-width:100%!important;overflow:hidden!important;text-overflow:ellipsis!important;white-space:nowrap!important;}";
    (document.head || document.documentElement).appendChild(fixCss);
    // ---- 聊天页底部兜底：会话内容溢出把滚动区撑高，导致输入框飘到中间、底下留白 ----
    try {
      var seatCss = document.createElement("style");
      seatCss.textContent = "[class*=\"_viewArea\"]{overflow:hidden!important;}"
        + "html,body{overscroll-behavior:none!important;}"
        + "[class*=\"_scrollBody\"]{overscroll-behavior-y:contain!important;}"
        + ".dfz-a2a-bar{flex:0 0 auto!important;display:flex!important;align-items:center!important;"
        + "margin:6px 10px 10px!important;padding:12px 14px!important;border-radius:14px!important;"
        + "background:#FFF6EC!important;border:1px solid #F3E2CF!important;cursor:pointer!important;}"
        + ".dfz-a2a-bar .t{font-size:14px!important;font-weight:600!important;color:#C97B4A!important;}"
        + ".dfz-a2a-bar .d{margin-left:8px!important;font-size:12px!important;color:#9A8C7E!important;flex:1 1 0!important;}"
        + ".dfz-a2a-bar .c{color:#C9B7A5!important;font-size:17px!important;line-height:1!important;}";
      (document.head || document.documentElement).appendChild(seatCss);
    } catch (e) { }
    var fixDialogs = function () {
      var els = document.querySelectorAll('[role="dialog"]');
      for (var i = 0; i < els.length; i++) {
        var e = els[i];
        if (e.className && String(e.className).indexOf("dfz-fixed") >= 0) continue;
        var r = e.getBoundingClientRect();
        if (r.width < 60 || r.height < 30) continue;
        if (r.top < window.innerHeight - 10) continue;
        e.className = String(e.className || "") + " dfz-fixed";
      }
      var stale = document.querySelectorAll(".dfz-fixed");
      for (var s = 0; s < stale.length; s++) {
        var q = stale[s].getBoundingClientRect();
        if (q.width < 60 || q.height < 30) {
          stale[s].className = String(stale[s].className || "").replace(/\s*dfz-fixed/g, "");
        }
      }
    };
    // ---- 设置面板里塞一个 Agent2API 入口 ----
    var injectA2a = function () {
      // 入口挂在「设置」面板里。老 WebView 不支持 100dvh，面板被打上 .dfz-fixed 兜底标记，
      // 可以靠它定位；新 WebView 布局正常不会有这个类，所以改成以面板内的 navList 为锚点，
      // 向上找所属的 dialog 容器，两套都能命中。
      var ps = document.querySelectorAll('.dfz-fixed, [role="dialog"]');
      var seen = [];
      for (var i = 0; i < ps.length; i++) {
        var p = ps[i];
        var nav = p.querySelector('[class*="_navList"]');
        if (!nav) continue;
        var host = (nav.closest && nav.closest('[role="dialog"]')) || p;
        if (!host || host.querySelector(".dfz-a2a-bar")) continue;
        var dup = false;
        for (var k = 0; k < seen.length; k++) { if (seen[k] === host) { dup = true; break; } }
        if (dup) continue;
        seen.push(host);
        var bar = document.createElement("div");
        bar.className = "dfz-a2a-bar";
        bar.innerHTML = '<span class="t">Agent2API</span><span class="d">模型 · 账号 · 签到</span><span class="c">\u203a</span>';
        bar.addEventListener("click", function (ev) {
          ev.preventDefault();
          ev.stopPropagation();
          try { if (window.DFZ && window.DFZ.openA2A) window.DFZ.openA2A(); } catch (err) { }
        }, true);
        host.appendChild(bar);
      }
    };
    window.addEventListener("load", fixDialogs);
    new MutationObserver(fixDialogs).observe(document.documentElement, { childList: true, subtree: true });
    setInterval(function () { fixDialogs(); injectA2a(); }, 1200);
  } catch (e) { }

  // ---- 毛玻璃兜底（Chrome 83 不支持 backdrop-filter：浮层材质层不绘制，背后内容直接透出，看起来像文字重叠） ----
  try {
    var solidSel = {};
    var walkRules = function (list) {
      for (var i = 0; i < list.length; i++) {
        var r = list[i];
        if (r.cssRules && !r.selectorText) { walkRules(r.cssRules); continue; }
        if (!r.style || !r.selectorText) continue;
        var bf = r.style.getPropertyValue("backdrop-filter") || r.style.getPropertyValue("-webkit-backdrop-filter");
        if (bf && bf !== "none") solidSel[r.selectorText] = 1;
      }
    };
    var buildSolid = function () {
      var sheets = document.styleSheets;
      for (var i = 0; i < sheets.length; i++) {
        try { if (sheets[i].cssRules) walkRules(sheets[i].cssRules); } catch (e2) { }
      }
      var arr = [], surfs = [], masks = [];
      for (var k in solidSel) {
        if (!solidSel.hasOwnProperty(k)) { continue; }
        arr.push(k);
        if (/mask|scrim|backdrop|overlay|dim/i.test(k)) { masks.push(k); } else { surfs.push(k); }
      }
      if (!arr.length) { return; }
      var st = document.getElementById("dfz-solid");
      if (!st) { st = document.createElement("style"); st.id = "dfz-solid"; (document.head || document.documentElement).appendChild(st); }
      var css = arr.join(",") + "{background-color:#ffffff!important;backdrop-filter:none!important;-webkit-backdrop-filter:none!important;}";
      // 暗色主题：浮层用深灰实底，遮罩用半透明黑，别再一片惨白
      if (surfs.length) { css += "@media (prefers-color-scheme: dark){" + surfs.join(",") + "{background-color:#26272a!important;}}"; }
      if (masks.length) { css += "@media (prefers-color-scheme: dark){" + masks.join(",") + "{background-color:rgba(0,0,0,.55)!important;}}"; }
      st.textContent = css;
      try { console.log("DFZGLASS solid " + arr.length); } catch (e3) { }
    };
    buildSolid();
    window.addEventListener("load", buildSolid);
    setTimeout(buildSolid, 1200);
    setTimeout(buildSolid, 4000);
  } catch (e) { }

  // ---- 弹出菜单排版（Chrome 83 没有 flex gap，图标紧贴文字） ----
  try {
    var menuCss = document.createElement("style");
    menuCss.id = "dfz-menu";
    menuCss.textContent =
      '[role="menu"]{min-width:0!important;max-width:86vw!important;padding:6px!important;background-color:#ffffff!important;border:.5px solid rgba(0,0,0,.08)!important;box-shadow:0 8px 24px rgba(0,0,0,.12)!important;}' +
      '@media (prefers-color-scheme: dark){[role="menu"]{background-color:#232324!important;border-color:rgba(255,255,255,.12)!important;box-shadow:0 10px 28px rgba(0,0,0,.6)!important;}}' +
      '[role="menu"] [role="menuitem"]{display:flex!important;align-items:center!important;padding:10px 12px!important;min-height:40px!important;line-height:20px!important;white-space:nowrap!important;}' +
      '[role="menu"] [role="menuitem"] > span:first-child{margin-right:10px!important;flex:0 0 16px!important;width:16px!important;height:16px!important;overflow:hidden!important;}' +
      '[role="menu"] [role="menuitem"] svg{display:block!important;width:16px!important;height:16px!important;overflow:hidden!important;}';
    (document.head || document.documentElement).appendChild(menuCss);
  } catch (e) { }
})();
