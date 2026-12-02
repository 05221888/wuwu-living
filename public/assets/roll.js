/* ─────────────────────────────────────────────────────────────
   大肥猪 · 数字滚动 roll.js
   只做一件事：把一个元素里的数字按“变化方向”滚过去，而不是直接跳。
   9→0 依然是向上滚（方向看数值大小，不看单个数位），这就是机械里程表的手感。
   非数字（—、1.2 GB 这类混合文本）不做滚动，避免误读。
   ───────────────────────────────────────────────────────────── */
(function () {
  var calm = window.wwCalmMotion || function () { return false; };
  var STAGGER = 22;
  var DUR = 320;

  function numeric(text) {
    var t = String(text).replace(/[,，\s]/g, '');
    return /^-?\d+(\.\d+)?$/.test(t) ? parseFloat(t) : null;
  }

  function fade(el, next) {
    var prev = el.textContent;
    el.textContent = next;
    if (calm() || prev === next || !el.animate) return;
    el.animate([{ opacity: .35 }, { opacity: 1 }], { duration: 180, easing: 'ease-out' });
  }

  function slideWhole(el, next, dir) {
    if (!el.animate) { el.textContent = next; return; }
    var prev = el.textContent;
    var wrap = document.createElement('span');
    wrap.style.cssText = 'position:relative;display:inline-block;overflow:hidden;vertical-align:baseline';
    var oldN = document.createElement('span');
    oldN.textContent = prev;
    oldN.style.cssText = 'display:block';
    var newN = document.createElement('span');
    newN.textContent = next;
    newN.style.cssText = 'position:absolute;left:0;top:0;white-space:nowrap';
    wrap.appendChild(oldN);
    wrap.appendChild(newN);
    el.textContent = '';
    el.appendChild(wrap);
    var run = dir < 0 ? -1 : 1;
    oldN.animate([
      { translate: '0 0', opacity: 1 },
      { translate: '0 ' + (-100 * run) + '%', opacity: 0 }
    ], { duration: DUR, easing: 'cubic-bezier(.16,1,.3,1)', fill: 'forwards' });
    var a = newN.animate([
      { translate: '0 ' + (100 * run) + '%', opacity: 0 },
      { translate: '0 0', opacity: 1 }
    ], { duration: DUR, easing: 'cubic-bezier(.16,1,.3,1)', fill: 'forwards' });
    a.onfinish = function () { el.textContent = next; };
  }

  function digits(el, prev, next, dir) {
    var frag = document.createDocumentFragment();
    var anims = [];
    for (var i = 0; i < next.length; i++) {
      var ch = next[i];
      var old = prev[i] || '';
      if (!/\d/.test(ch) || !/\d/.test(old)) {
        var plain = document.createElement('span');
        plain.textContent = ch;
        plain.style.cssText = 'display:inline-block';
        frag.appendChild(plain);
        continue;
      }
      var col = document.createElement('span');
      col.style.cssText = 'position:relative;display:inline-block;overflow:hidden;height:1em;line-height:1;vertical-align:baseline';
      var o = document.createElement('span');
      o.textContent = old;
      o.style.cssText = 'display:block;height:1em;line-height:1';
      var n = document.createElement('span');
      n.textContent = ch;
      n.style.cssText = 'position:absolute;left:0;top:0;width:100%;height:1em;line-height:1';
      col.appendChild(o);
      col.appendChild(n);
      frag.appendChild(col);
      var run = dir < 0 ? -1 : 1;
      anims.push({ o: o, n: n, delay: i * STAGGER, run: run });
    }
    el.textContent = '';
    el.appendChild(frag);
    anims.forEach(function (a) {
      a.o.animate([
        { translate: '0 0', opacity: 1 },
        { translate: '0 ' + (-100 * a.run) + '%', opacity: 0 }
      ], { duration: DUR, delay: a.delay, easing: 'cubic-bezier(.45,0,.6,1)', fill: 'forwards' });
      a.n.animate([
        { translate: '0 ' + (100 * a.run) + '%' },
        { translate: '0 0' }
      ], { duration: DUR, delay: a.delay, easing: 'cubic-bezier(.16,1,.3,1)', fill: 'forwards' });
    });
    setTimeout(function () { el.textContent = next; }, DUR + STAGGER * anims.length + 30);
  }

  function rollTo(el, value) {
    if (!el) return;
    var next = value == null ? '' : String(value);
    var prev = el.getAttribute('data-ww-roll');
    if (prev === null) prev = el.textContent;
    el.setAttribute('data-ww-roll', next);
    if (prev === next) return;

    var a = numeric(prev);
    var b = numeric(next);
    if (a === null || b === null) return fade(el, next);
    if (calm()) { el.textContent = next; return; }

    var dir = b > a ? 1 : (b < a ? -1 : 1);
    if (prev.length === next.length && /^[\d,.]+$/.test(prev) && /^[\d,.]+$/.test(next)) {
      digits(el, prev, next, dir);
    } else {
      slideWhole(el, next, dir);
    }
  }

  window.wwRoll = rollTo;
})();
