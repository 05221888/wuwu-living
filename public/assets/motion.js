/* ─────────────────────────────────────────────────────────────
   大肥猪 · 手感层 motion.js
   只做两件事：
   1) 按下 45ms 硬切入，松手走解析式阻尼弹簧（带过冲、可被打断）；
   2) 对外暴露 window.wwSpring，给需要真弹簧的组件用（长按确认、抽屉等）。
   不接管业务逻辑，不改任何路由或接口。
   ───────────────────────────────────────────────────────────── */
(function () {
  var reduce = window.matchMedia ? window.matchMedia('(prefers-reduced-motion: reduce)') : null;
  function calm() { return !!(reduce && reduce.matches); }
  function clamp(v, a, b) { return Math.min(b, Math.max(a, v)); }

  /* 解析式阻尼弹簧：按时间采样，掉帧、切标签页回来都不会跳。
     x(t) = e^(-15t) · (d·cos(13t) + (v0 + 15d)/13 · sin(13t)) */
  function springValue(initial, paint) {
    var value = initial;
    var frame = 0;
    function stop() { if (frame) cancelAnimationFrame(frame); frame = 0; }
    function set(next) { stop(); value = next; paint(value); }
    function to(target, velocity) {
      stop();
      if (calm()) return set(target);
      var from = value;
      var start = performance.now();
      var v0 = clamp((velocity || [])[0] || 0, -1100, 1100);
      function tick(now) {
        var t = Math.max(0, now - start) / 1000;
        if (t >= 0.48) return set(target);
        var decay = Math.exp(-15 * t);
        var d = from - target;
        value = target + decay * (d * Math.cos(13 * t) + (v0 + 15 * d) / 13 * Math.sin(13 * t));
        paint(value);
        frame = requestAnimationFrame(tick);
      }
      frame = requestAnimationFrame(tick);
    }
    return { get value() { return value; }, set: set, to: to, stop: stop };
  }

  window.wwSpring = springValue;
  window.wwCalmMotion = calm;

  /* ── 按压反馈 ────────────────────────────────────────────────
     用独立的 scale 属性，不和组件自己的 transform / translate 打架。 */
  var SELECTOR = 'button,[role="button"],a.btn,.linkable,.room-row,.room-mini,.entry.linkable';
  var SKIP = 'input,textarea,select,label,.ph,[data-no-press],[disabled],[aria-disabled="true"]';
  var PRESS = 0.972;
  var active = null;

  function parseScale(el) {
    var s = (getComputedStyle(el).scale || '').trim();
    if (!s || s === 'none') return 1;
    var v = parseFloat(s.split(' ')[0]);
    return isNaN(v) ? 1 : v;
  }

  function begin(el) {
    if (active || calm()) return;
    active = { el: el, x: 0, y: 0, spring: null };
    el.style.transition = 'scale var(--dur-press,45ms) cubic-bezier(.2,.8,.2,1)';
    el.style.scale = String(PRESS);
    el.dataset.wwPressing = '';
  }

  function end(canceled) {
    if (!active) return;
    var el = active.el;
    var from = canceled ? 1 : parseScale(el);
    el.style.transition = 'none';
    delete el.dataset.wwPressing;
    var spring = springValue(from, function (v) {
      el.style.scale = v === 1 ? '' : String(v);
    });
    spring.to(1, [0]);
    active = null;
    setTimeout(function () {
      if (!el.dataset.wwPressing) {
        el.style.scale = '';
        el.style.transition = '';
      }
    }, 560);
  }

  document.addEventListener('pointerdown', function (e) {
    if (e.button !== 0 || !e.isPrimary) return;
    var el = e.target && e.target.closest ? e.target.closest(SELECTOR) : null;
    if (!el || el.closest(SKIP)) return;
    begin(el);
    if (active) { active.x = e.clientX; active.y = e.clientY; }
  }, true);

  document.addEventListener('pointermove', function (e) {
    if (!active) return;
    if (Math.abs(e.clientX - active.x) > 9 || Math.abs(e.clientY - active.y) > 9) end(true);
  }, true);

  ['pointerup', 'pointercancel', 'blur'].forEach(function (type) {
    window.addEventListener(type, function () { end(type === 'pointerup' ? false : true); }, true);
  });
  document.addEventListener('visibilitychange', function () { end(true); }, true);
})();
