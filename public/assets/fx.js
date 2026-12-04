/* ─────────────────────────────────────────────────────────────
   大肥猪 · 交互层  fx.js
   2026-12-04 · v6

   只做五件「不改结构、只加手感」的事，任何一项失败都不影响页面：
   1. 聚光跟随：鼠标在卡片上移动时，把坐标写进 --mx/--my（rAF 合并）；
   2. 环境光：hover / 聚焦某间房时，页面背景那抹光换成这间房的颜色；
   3. 数字占位：读不到的「—」改成一道细横线，不是一根粗色条；
   4. 顶栏吸顶：滚过 2px 给 .top 加 .is-stuck，底边线才出现；
   5. 入场错峰：首屏卡片按 28ms 一档依次淡入，只做一次。
   ───────────────────────────────────────────────────────────── */
(function () {
  'use strict';
  if (window.__dfzFx) return;
  window.__dfzFx = true;

  var root = document.documentElement;
  var fine = !window.matchMedia || window.matchMedia('(hover:hover) and (pointer:fine)').matches;
  var reduce = window.matchMedia && window.matchMedia('(prefers-reduced-motion:reduce)').matches;

  /* ── 1. 聚光跟随 ─────────────────────────────────────── */
  var SPOT = '.card,.room-row,.room-mini,.today,.lede,.note,.preset,.task,.entry,.seg';
  var raf = 0, last = null;

  function paint() {
    raf = 0;
    if (!last) return;
    var el = last.el, r = last.r, x = last.x - r.left, y = last.y - r.top;
    el.style.setProperty('--mx', x.toFixed(1) + 'px');
    el.style.setProperty('--my', y.toFixed(1) + 'px');
  }

  if (fine) {
    document.addEventListener('mousemove', function (e) {
      var el = e.target && e.target.closest ? e.target.closest(SPOT) : null;
      if (!el) { last = null; return; }
      if (!last || last.el !== el) last = { el: el, r: el.getBoundingClientRect(), x: e.clientX, y: e.clientY };
      else { last.x = e.clientX; last.y = e.clientY; }
      if (!raf) raf = requestAnimationFrame(paint);
    }, { passive: true });
  }

  /* ── 2. 环境光 ───────────────────────────────────────── */
  var ROOMS = ['magnet', 'book', 'music', 'vod', 'listen', 'download', 'library', 'media',
    'notes', 'calendar', 'photos', 'cast', 'jiexi', 'cleanup', 'remind', 'tools', 'vault'];
  var amb = null, ambOn = null;

  function buildAmbient() {
    if (amb) return;
    amb = document.createElement('div');
    amb.className = 'fx-amb';
    amb.setAttribute('aria-hidden', 'true');
    var frag = document.createDocumentFragment();
    ROOMS.forEach(function (id) {
      var i = document.createElement('i');
      i.setAttribute('data-room', id);
      frag.appendChild(i);
    });
    amb.appendChild(frag);
    (document.body || root).appendChild(amb);
  }

  function setAmbient(id) {
    if (id === ambOn) return;
    buildAmbient();
    var all = amb.children;
    for (var i = 0; i < all.length; i++) {
      all[i].classList.toggle('on', all[i].getAttribute('data-room') === id);
    }
    ambOn = id;
  }

  function roomOf(el) {
    if (!el || !el.closest) return null;
    var row = el.closest('.room-row[data-id],.room-mini[data-room],[data-room]');
    if (!row) return null;
    return row.getAttribute('data-id') || row.getAttribute('data-room');
  }

  document.addEventListener('mouseover', function (e) { setAmbient(roomOf(e.target)); }, { passive: true });
  document.addEventListener('focusin', function (e) { var id = roomOf(e.target); if (id) setAmbient(id); });
  /* mouseleave 不冒泡，得挂在根元素上才收得到 */
  root.addEventListener('mouseleave', function () { setAmbient(null); }, { passive: true });

  /* ── 3. 数字占位：文本就是「—」的数字，标成细横线 ─────── */
  var FIG = '.fig b,.entry-main,.stat b,.host-cell b,.mini-stat b,.sfig b,.big,.hero .big';
  var dashTimer = 0;

  function markDash() {
    var list = document.querySelectorAll(FIG);
    for (var i = 0; i < list.length; i++) {
      var el = list[i];
      var t = (el.textContent || '').trim();
      var isDash = (t === '—' || t === '-' || t === '--' || t === '——');
      if (isDash && !el.classList.contains('is-dash')) el.classList.add('is-dash');
      else if (!isDash && el.classList.contains('is-dash')) el.classList.remove('is-dash');
    }
  }

  function queueDash() {
    if (dashTimer) return;
    dashTimer = setTimeout(function () { dashTimer = 0; markDash(); }, 180);
  }

  function watchDash() {
    try {
      var mo = new MutationObserver(queueDash);
      mo.observe(document.body, { subtree: true, childList: true, characterData: true });
    } catch (e) { /* 老 WebView 没有 MutationObserver：只做首扫 */ }
  }

  /* ── 4. 顶栏吸顶 ─────────────────────────────────────── */
  var top = null, stuck = false;
  function onScroll() {
    if (!top) return;
    var s = (window.scrollY || window.pageYOffset || 0) > 2;
    if (s !== stuck) { stuck = s; top.classList.toggle('is-stuck', s); }
  }

  /* ── 5. 入场错峰 ─────────────────────────────────────── */
  var STAG = '.room-row,.card,.note,.preset,.task,.ph,.tool,.today,.entry';
  function stagger() {
    if (reduce) return;
    var list = document.querySelectorAll(STAG);
    for (var i = 0; i < list.length; i++) {
      var el = list[i];
      if (el.classList.contains('fx-in')) continue;
      /* 页面自己已经给它写了动画的，不抢（否则摘掉类时原动画会重播） */
      var name = '';
      try { name = window.getComputedStyle(el).animationName || ''; } catch (e) {}
      if (name && name !== 'none') continue;
      el.classList.add('fx-in');
      el.style.setProperty('--i', String(Math.min(i, 14)));
    }
  }

  function boot() {
    top = document.querySelector('.top');
    if (top) {
      window.addEventListener('scroll', onScroll, { passive: true });
      onScroll();
    }
    markDash();
    watchDash();
    stagger();
    /* 房间页的内容多数是接口回来后由脚本铺的，boot 时还不在 DOM 里。
       这里盯着 DOM 变化补扫一次（防抖），晚到的卡片照样错峰入场。 */
    var stagTimer = 0;
    try {
      new MutationObserver(function () {
        if (stagTimer) return;
        stagTimer = setTimeout(function () { stagTimer = 0; stagger(); }, 260);
      }).observe(document.body || root, { childList: true, subtree: true });
    } catch (e) {}
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();

  /* 主题切换后重扫一遍（房色变了，占位与卡片都得跟上） */
  try {
    new MutationObserver(function () { queueDash(); })
      .observe(root, { attributes: true, attributeFilter: ['data-theme'] });
  } catch (e) {}
})();
