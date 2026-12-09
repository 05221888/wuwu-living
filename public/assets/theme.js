/* ─────────────────────────────────────────────────────────────
   大肥猪 · 主题切换器  theme.js
   2026-12-02

   · 三段色点：瓷（暖瓷纸底，默认）/ 夜（暗夜极光）/ 卷（原版）
   · 选择写 localStorage，全站与多标签同步
   · 只动 <html data-theme>，不碰业务与路由
   · 舞台 iframe 内不重复注入（外层已有）
   ───────────────────────────────────────────────────────────── */
(function () {
  'use strict';

  var KEY = 'ww-theme';
  var META = { classic: '#0a0d0b', aurora: '#06070d', bento: '#f7f2e9' };
  var LIST = [
    { k: 'bento',   c: '#c2552a', n: '瓷 · 暖瓷纸底（默认）' },
    { k: 'aurora',  c: '#8b7cff', n: '夜 · 暗夜极光' },
    { k: 'classic', c: '#c9a26b', n: '卷 · 原版（暖黑象牙）' }
  ];

  function read() {
    if (window.__wwThemeForce) return window.__wwThemeForce;
    try {
      var v = localStorage.getItem(KEY);
      if (v === 'aurora' || v === 'bento' || v === 'classic') return v;
    } catch (e) {}
    return 'bento';
  }

  var current = read();

  function paintMeta(k) {
    var m = document.querySelector('meta[name="theme-color"]');
    if (m) m.setAttribute('content', META[k] || META.classic);
  }

  function apply(k, persist) {
    current = k;
    var root = document.documentElement;
    if (k === 'classic') root.removeAttribute('data-theme');
    else root.setAttribute('data-theme', k);
    paintMeta(k);
    if (persist) {
      try { localStorage.setItem(KEY, k); } catch (e) {}
    }
    var box = document.querySelector('.ww-theme');
    if (box) {
      Array.prototype.forEach.call(box.querySelectorAll('button'), function (b) {
        b.setAttribute('aria-checked', String(b.getAttribute('data-set') === k));
      });
    }
    pushFrames(k);
  }

  /* 把当前主题推给同源内嵌页（影库套下载中心、书房套阅读器这类） */
  function pushFrames(k) {
    if (window.self !== window.top) return;
    var fs = document.querySelectorAll('iframe');
    for (var i = 0; i < fs.length; i++) {
      try {
        var w = fs[i].contentWindow;
        if (w && w.wwTheme && typeof w.wwTheme.sync === 'function') w.wwTheme.sync(k);
      } catch (e) {}
    }
  }

  function build() {
    // 舞台/嵌入态的 iframe 里不再放第二套
    if (window.self !== window.top) return null;
    if (document.documentElement.hasAttribute('data-embedded')) return null;

    var host = document.querySelector('.top-right') ||
               document.querySelector('.top-act') ||
               document.querySelector('.top') ||
               document.querySelector('.bar');
    if (!host) return null;

    var box = document.createElement('div');
    box.className = 'ww-theme';
    box.setAttribute('role', 'radiogroup');
    box.setAttribute('aria-label', '界面主题');
    box.setAttribute('data-ready', '0');

    LIST.forEach(function (it) {
      var b = document.createElement('button');
      b.type = 'button';
      b.setAttribute('role', 'radio');
      b.setAttribute('data-set', it.k);
      b.setAttribute('aria-label', it.n);
      b.setAttribute('title', it.n);
      b.setAttribute('aria-checked', String(it.k === current));
      b.innerHTML = '<i style="--c:' + it.c + '"></i>';
      b.addEventListener('click', function () { apply(it.k, true); });
      box.appendChild(b);
    });

    // 键盘：左右切换
    box.addEventListener('keydown', function (e) {
      if (e.key !== 'ArrowRight' && e.key !== 'ArrowLeft') return;
      e.preventDefault();
      var i = -1;
      LIST.forEach(function (it, n) { if (it.k === current) i = n; });
      var next = (i + (e.key === 'ArrowRight' ? 1 : -1) + LIST.length) % LIST.length;
      apply(LIST[next].k, true);
      var btn = box.querySelector('[data-set="' + LIST[next].k + '"]');
      if (btn) btn.focus();
    });

    // 放在时钟前；没有时钟就放最后
    var clock = host.querySelector('.clock');
    if (clock && clock.parentNode === host) host.insertBefore(box, clock);
    else host.appendChild(box);

    box.setAttribute('data-ready', '1');
    return box;
  }

  function boot() {
    apply(current, false);
    build();
    // 内嵌页晚加载完时补一次
    var fs = document.querySelectorAll('iframe');
    for (var i = 0; i < fs.length; i++) {
      (function (f) {
        f.addEventListener('load', function () { pushFrames(current); });
      })(fs[i]);
    }
    window.addEventListener('load', function () { pushFrames(current); });
    // 多标签同步
    window.addEventListener('storage', function (e) {
      if (e.key !== KEY) return;
      var v = e.newValue;
      if (v !== 'aurora' && v !== 'bento' && v !== 'classic') v = 'classic';
      if (v !== current) apply(v, false);
    });
  }

  if (document.readyState === 'loading') {
    document.addEventListener('DOMContentLoaded', boot);
  } else {
    boot();
  }

  // 给外部（舞台壳、父页）留一个入口
  window.wwTheme = {
    get: function () { return current; },
    set: function (k) { apply(k, true); },
    sync: function (k) { if (k !== current) apply(k, false); }   // 只跟色，不写存储、不建 UI
  };
})();
