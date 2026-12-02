/**
 * 书房 · 朗读
 * 把「正在读的这一章」丢给听书台（/listen）转成音频，就地播放。
 * 不改书房本身的逻辑，只往工具栏塞一个按钮 + 底部一条播放条。
 */
(function () {
  if (window.__readingTTS) return;
  window.__readingTTS = true;

  var API = '/listen';
  var V = { bookId: null, chapters: 0, cue: 0, timer: 0, poll: 0, audio: null, lastKey: '' };

  var CSS = ''
    + '#ttsBar{position:fixed;left:0;right:0;bottom:0;z-index:80;display:none;align-items:center;gap:10px;'
    + 'padding:9px 14px calc(9px + env(safe-area-inset-bottom));background:rgba(10,13,11,.94);backdrop-filter:blur(14px);'
    + 'border-top:1px solid rgba(239,233,221,.18);font-family:-apple-system,BlinkMacSystemFont,"PingFang SC",sans-serif;color:#efe9dd}'
    + '#ttsBar.on{display:flex}'
    + '#ttsBar .t{min-width:0;flex:0 1 auto;max-width:34%;font-size:12.5px;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}'
    + '#ttsBar .s{font-size:11px;color:#9c9589;white-space:nowrap;font-variant-numeric:tabular-nums}'
    + '#ttsBar button{width:30px;height:30px;border:1px solid transparent;border-radius:50%;color:#c0b7a9;font-size:13px;'
    + 'display:grid;place-items:center;background:none;cursor:pointer}'
    + '#ttsBar button:hover{color:#efe9dd;border-color:rgba(239,233,221,.18)}'
    + '#ttsBar #ttsPlay{width:38px;height:38px;background:#d8a662;color:#14100a;border-color:transparent}'
    + '#ttsBar select{appearance:none;background:transparent;border:1px solid rgba(239,233,221,.18);border-radius:2px;'
    + 'color:#c0b7a9;font-size:11px;padding:4px 6px;cursor:pointer}'
    + '#ttsBar input[type=range]{-webkit-appearance:none;appearance:none;height:2px;flex:1;min-width:60px;'
    + 'background:rgba(239,233,221,.16);border-radius:2px;outline:none}'
    + '#ttsBar input[type=range]::-webkit-slider-thumb{-webkit-appearance:none;width:10px;height:10px;border-radius:50%;background:#efe9dd}'
    + '#ttsBar .x{color:#9c9589}'
    + '#ttsBar .dot{width:7px;height:7px;border-radius:50%;background:#d8a662;flex:0 0 auto}'
    + '#ttsBar .dot.wait{animation:ttsPulse 1.1s infinite}'
    + '@keyframes ttsPulse{0%,100%{opacity:.25}50%{opacity:1}}'
    + '@media(max-width:880px){#ttsBar{flex-wrap:wrap;gap:7px}#ttsBar .t{max-width:60%;order:1}'
    + '#ttsBar input[type=range]{order:9;flex:1 1 100%}}';

  function el(html) {
    var d = document.createElement('div');
    d.innerHTML = html.trim();
    return d.firstChild;
  }

  function mountStyle() {
    if (document.getElementById('ttsStyle')) return;
    var s = document.createElement('style');
    s.id = 'ttsStyle';
    s.textContent = CSS;
    document.head.appendChild(s);
  }

  function mountButton() {
    var tools = document.querySelector('.reader-toolbar .tools');
    if (!tools || document.getElementById('ttsChapter')) return false;
    var b = document.createElement('button');
    b.type = 'button';
    b.id = 'ttsChapter';
    b.title = '把这一章念给我听（听书台）';
    b.textContent = '🎧 朗读';
    b.addEventListener('click', speakChapter);
    tools.insertBefore(b, tools.firstChild);
    return true;
  }

  var bar, audio;

  function mountBar() {
    if (document.getElementById('ttsBar')) return;
    bar = el(
      '<div id="ttsBar">' +
        '<i class="dot" id="ttsDot"></i>' +
        '<b class="t" id="ttsTitle">—</b>' +
        '<span class="s" id="ttsStatus">准备中</span>' +
        '<button id="ttsBack" title="退 15 秒">↺</button>' +
        '<button id="ttsPlay" title="播放 / 暂停">▶</button>' +
        '<button id="ttsFwd" title="进 15 秒">↻</button>' +
        '<select id="ttsRate" title="播放速度">' +
          '<option value="0.75">0.75×</option><option value="0.9">0.9×</option><option value="1" selected>1.0×</option>' +
          '<option value="1.25">1.25×</option><option value="1.5">1.5×</option><option value="1.8">1.8×</option>' +
          '<option value="2">2.0×</option><option value="2.5">2.5×</option><option value="3">3.0×</option><option value="4">4.0×</option>' +
        '</select>' +
        '<input type="range" id="ttsSeek" min="0" max="1000" value="0" />' +
        '<span class="s" id="ttsTime">0:00 / 0:00</span>' +
        '<button class="x" id="ttsClose" title="收起">×</button>' +
      '</div>'
    );
    document.body.appendChild(bar);
    audio = new Audio();
    audio.preload = 'metadata';
    window.__ttsAudio = audio;   // 便于排查用，不影响功能

    var $ = function (id) { return document.getElementById(id); };
    $('ttsPlay').addEventListener('click', function () {
      if (audio.paused) audio.play().catch(function () {}); else audio.pause();
    });
    $('ttsBack').addEventListener('click', function () { audio.currentTime = Math.max(0, audio.currentTime - 15); });
    $('ttsFwd').addEventListener('click', function () { audio.currentTime = Math.min(audio.duration || 1e9, audio.currentTime + 15); });
    $('ttsRate').addEventListener('change', function () { audio.playbackRate = parseFloat(this.value) || 1; });
    $('ttsClose').addEventListener('click', function () {
      audio.pause();
      bar.classList.remove('on');
      document.body.style.paddingBottom = '';
      liftNotify(false);
    });
    $('ttsSeek').addEventListener('input', function () {
      var d = audio.duration || 0;
      if (d) audio.currentTime = this.value / 1000 * d;
    });
    audio.addEventListener('play', function () { $('ttsPlay').textContent = '❙❙'; });
    audio.addEventListener('pause', function () { $('ttsPlay').textContent = '▶'; });
    audio.addEventListener('timeupdate', function () {
      var d = audio.duration || 0;
      $('ttsSeek').value = d ? Math.round(audio.currentTime / d * 1000) : 0;
      $('ttsTime').textContent = fmt(audio.currentTime) + ' / ' + fmt(d);
    });
    audio.addEventListener('ended', function () { $('ttsStatus').textContent = '这一章念完了'; });
  }

  // 书房右下角有个「消息记录」浮标，别被播放条压住
  function liftNotify(up) {
    var n = document.getElementById('ww-notify-entry');
    if (n) n.style.bottom = up ? '74px' : '';
    var p = document.getElementById('ww-notify-panel');
    if (p && up) p.style.bottom = '108px';
  }

  function fmt(s) {
    s = Math.max(0, Math.floor(s || 0));
    var m = Math.floor(s / 60), x = s % 60;
    return m + ':' + String(x).padStart(2, '0');
  }

  function toast(msg) {
    var t = document.getElementById('ttsToast');
    if (!t) {
      t = el('<div id="ttsToast" style="position:fixed;left:50%;bottom:86px;transform:translateX(-50%);z-index:90;'
        + 'background:rgba(239,233,221,.95);color:#0a0d0b;font-size:12.5px;padding:8px 16px;border-radius:2px;'
        + 'font-family:-apple-system,\'PingFang SC\',sans-serif;opacity:0;transition:.2s;pointer-events:none"></div>');
      document.body.appendChild(t);
    }
    t.textContent = msg;
    t.style.opacity = '1';
    clearTimeout(t._t);
    t._t = setTimeout(function () { t.style.opacity = '0'; }, 2200);
  }

  function chapterNow() {
    var title = ((document.getElementById('chapterTitle') || {}).textContent || '').trim();
    var kicker = ((document.getElementById('chapterKicker') || {}).textContent || '').trim();
    var ps = Array.prototype.slice.call(document.querySelectorAll('#chapterContent p'))
      .map(function (p) { return (p.textContent || '').trim(); })
      .filter(function (x) { return x && x.length > 1; });
    return { title: title, kicker: kicker, text: ps.join('\n\n') };
  }

  function setName(title) {
    var t = document.getElementById('ttsTitle');
    if (t) { t.textContent = title; t.title = title; }
  }
  function setStatus(s, waiting) {
    var e = document.getElementById('ttsStatus');
    if (e) e.textContent = s;
    var d = document.getElementById('ttsDot');
    if (d) d.className = 'dot' + (waiting ? ' wait' : '');
  }

  function speakChapter() {
    mountBar();
    var c = chapterNow();
    if (c.text.replace(/\s/g, '').length < 80) { toast('这一章正文还不到 80 字，短了点'); return; }
    var name = (c.title || '书房朗读').slice(0, 40);
    var full = name + ' · ' + c.kicker.replace(/^第\s*/, '第');
    bar.classList.add('on');
    document.body.style.paddingBottom = '64px';
    liftNotify(true);
    setName(name);
    audio.pause();

    // 同一章已经转过就直接播
    if (V.lastKey === name + c.text.length && V.bookId) {
      setStatus('直接播');
      playCurrent();
      return;
    }
    setStatus('正在转换…', true);

    fetch(API + '/api/text', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ title: name, text: c.text })
    })
      .then(function (r) { return r.json(); })
      .then(function (d) {
        if (!d || !d.name) throw new Error((d && d.error) || '听书台没收下');
        V.lastKey = name + c.text.length;
        V.targetName = name;
        waitForBook(name, Date.now());
      })
      .catch(function (e) {
        setStatus('转不了：' + (e.message || e));
        toast('听书台没接上，先看看 /listen/ 能不能打开');
      });
  }

  function waitForBook(name, start) {
    clearTimeout(V.poll);
    if (Date.now() - start > 6 * 60 * 1000) { setStatus('等太久了，去听书房看看'); return; }
    fetch(API + '/api/books', { cache: 'no-store' })
      .then(function (r) { return r.json(); })
      .then(function (d) {
        var list = (d && d.books) || [];
        var b = null;
        for (var i = 0; i < list.length; i++) if (list[i].title === name) { b = list[i]; break; }
        if (!b) {
          var q = (d && d.queued) || [];
          var inq = q.some(function (x) { return (x.name || '').indexOf(name) === 0; });
          setStatus(inq ? '排队中…' : '正在准备…', true);
          V.poll = setTimeout(function () { waitForBook(name, start); }, 1200);
          return;
        }
        var ch1 = (b.chapters || [])[0];
        if (ch1 && ch1.ready) {
          V.bookId = b.id;
          V.ch = 1;
          setStatus('');
          playCurrent();
        } else {
          setStatus('转换中 ' + ((b.progress && b.progress.percent) || 0) + '%', true);
          V.poll = setTimeout(function () { waitForBook(name, start); }, 1500);
        }
      })
      .catch(function () {
        setStatus('连不上听书台', true);
        V.poll = setTimeout(function () { waitForBook(name, start); }, 3000);
      });
  }

  function playCurrent() {
    if (!V.bookId) return;
    var src = API + '/media/' + V.bookId + '/001.mp3';
    if (audio.src.indexOf(src) < 0) audio.src = src;
    audio.playbackRate = parseFloat((document.getElementById('ttsRate') || {}).value || 1) || 1;
    audio.play().then(function () { setStatus('在念'); }).catch(function () { setStatus('点播放开始'); });
  }

  // 键盘：听书条开着时，空格控制它而不是翻页
  document.addEventListener('keydown', function (e) {
    if (!bar || !bar.classList.contains('on')) return;
    if (e.target && /INPUT|SELECT|TEXTAREA/.test(e.target.tagName)) return;
    if (e.code === 'Space') { e.preventDefault(); if (audio.paused) audio.play().catch(function () {}); else audio.pause(); }
  });

  function boot() {
    mountStyle();
    mountBar();
    if (!mountButton()) {
      var n = 0;
      var t = setInterval(function () {
        if (mountButton() || ++n > 40) clearInterval(t);
      }, 500);
    }
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', boot);
  else boot();
})();
