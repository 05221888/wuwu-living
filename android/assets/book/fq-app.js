/* 番茄 App 通道：设备凭据 + 纯 JS 签名 + content_key 解密
 * 实测链路（2026-12-07）：
 *   1) 签名用红果六头纯 JS 实现（hg-client.js 的 __hongguoLocalSign）
 *   2) 正文走 reading.snssdk.com/reading/reader/full/v1/?item_id=<单数>&aid=1967...
 *      ★ 参数名必须是单数 item_id，复数 item_ids 一律 101003 PARAM_INVALID
 *   3) content 是 base64，AES-128-CBC，key=content_key，IV=content_key
 *   4) 解密后是 XHTML，<article> 内即正文
 */
(function (root) {
  'use strict';

  var DEFAULTS = {
    deviceId: '3990546000432300',
    installId: '3990546000436396',
    contentKey: 'flY5b2j/80uRChQZD6qcBA==',
    contentKeyVersion: 1316572894,
    aid: '1967',
    ua: 'com.phoenix.read/74532 (Linux; U; Android 11; zh_CN; SM-G9750; Build/V417IR;tt-ok/3.12.13.20)',
    host: 'reading.snssdk.com'
  };

  function b64ToBytes(s) {
    var bin = atob(s), n = bin.length, out = new Uint8Array(n);
    for (var i = 0; i < n; i++) out[i] = bin.charCodeAt(i);
    return out;
  }
  function bytesToB64(b) {
    var s = '', CH = 0x8000;
    for (var i = 0; i < b.length; i += CH) s += String.fromCharCode.apply(null, b.subarray(i, i + CH));
    return btoa(s);
  }
  function md5hex(str) {
    // 只用于 x-ss-stub（空体 = d41d8cd9...），无需完整实现
    return str ? null : 'd41d8cd98f00b204e9800998ecf8427e';
  }

  /* AES-128-CBC 解密，纯 JS（WebCrypto 在老 WebView 上对 AES-CBC 可用，优先用它） */
  function aesCbcDecrypt(keyBytes, ivBytes, dataBytes) {
    if (root.crypto && root.crypto.subtle && root.crypto.subtle.decrypt) {
      return root.crypto.subtle.importKey('raw', keyBytes, { name: 'AES-CBC' }, false, ['decrypt'])
        .then(function (k) { return root.crypto.subtle.decrypt({ name: 'AES-CBC', iv: ivBytes }, k, dataBytes); })
        .then(function (buf) { return new Uint8Array(buf); });
    }
    return Promise.reject(new Error('NO_WEBCRYPTO'));
  }

  function stripHtml(html) {
    var m = html.match(/<article[^>]*>([\s\S]*?)<\/article>/i);
    var body = m ? m[1] : html;
    return body
      .replace(/<br\s*\/?>/gi, '\n')
      .replace(/<\/p>/gi, '\n')
      .replace(/<[^>]+>/g, '')
      .replace(/&nbsp;/g, ' ')
      .replace(/&lt;/g, '<').replace(/&gt;/g, '>')
      .replace(/&quot;/g, '"').replace(/&#39;/g, "'")
      .replace(/&amp;/g, '&')
      .replace(/\n{3,}/g, '\n\n')
      .trim();
  }

  /* 统一出网：优先走原生 HG.hgFetch（支持自定义 header，且不受 CORS 限制），
     没有原生层时退回 fetch。 */
  var waiters = new Map();
  var seq = 0;
  root.__dfzFqDone = function (reqId, payload) {
    var w = waiters.get(String(reqId));
    if (!w) return;
    waiters.delete(String(reqId));
    clearTimeout(w.timer);
    var d;
    try { d = JSON.parse(payload); } catch (e) { d = { status: 0, error: 'bad payload' }; }
    w.resolve(d);
  };

  function netGet(url, headers, timeoutMs) {
    var HG = root.HG;
    if (HG && HG.hgFetch) {
      return new Promise(function (resolve) {
        var id = 'fq' + (++seq);
        var timer = setTimeout(function () {
          waiters.delete(id);
          resolve({ status: 0, error: 'timeout' });
        }, timeoutMs || 30000);
        waiters.set(id, { resolve: resolve, timer: timer });
        try { HG.hgFetch(id, url, 'GET', JSON.stringify(headers || {}), ''); }
        catch (e) { clearTimeout(timer); waiters.delete(id); resolve({ status: 0, error: String(e && e.message || e) }); }
      });
    }
    return fetch(url, { headers: headers || {} }).then(function (r) {
      return r.text().then(function (t) { return { status: r.status, text: t }; });
    }).catch(function (e) { return { status: 0, error: String(e && e.message || e) }; });
  }

  var signReady = null;
  function ensureSigner() {
    if (root.__hongguoLocalSign) return Promise.resolve(true);
    if (signReady) return signReady;
    signReady = new Promise(function (resolve) {
      var el = document.createElement('script');
      el.src = '/vod/hg-client.js?v=1';
      el.onload = function () { resolve(!!root.__hongguoLocalSign); };
      el.onerror = function () { resolve(false); };
      document.head.appendChild(el);
    });
    return signReady;
  }

  function signHeaders(url) {
    var epoch = Math.floor(Date.now() / 1000);
    var h = {};
    if (root.__hongguoLocalSign) {
      h = root.__hongguoLocalSign(url, null, epoch, {
        device_id: DEFAULTS.deviceId, install_id: DEFAULTS.installId, aid: 1967
      }) || {};
    }
    var out = {
      'User-Agent': DEFAULTS.ua,
      'Accept': 'application/json; charset=utf-8,application/x-protobuf',
      'x-ss-req-ticket': String(Date.now()),
      'x-tt-request-tag': 't=0;n=0',
      'sdk-version': '2',
      'x-vc-bdturing-sdk-version': '3.7.2.cn'
    };
    var stub = md5hex('');
    if (stub) out['x-ss-stub'] = stub;
    if (h['x-gorgon']) out['x-gorgon'] = h['x-gorgon'];
    if (h['x-khronos']) out['x-khronos'] = h['x-khronos'];
    return out;
  }

  function baseQuery() {
    return 'aid=' + DEFAULTS.aid
      + '&install_id=' + DEFAULTS.installId
      + '&device_id=' + DEFAULTS.deviceId
      + '&device_platform=android';
  }

  /* 搜索：免签名通道 */
  function search(kw) {
    var u = 'https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?'
      + 'device_platform=android&parent_enterfrom=novel_channel_search.tab.'
      + '&offset=0&aid=' + DEFAULTS.aid + '&q=' + encodeURIComponent(kw);
    return netGet(u, { 'User-Agent': DEFAULTS.ua })
      .then(function (res) {
        if (!res.text) throw new Error(res.error || 'EMPTY_SEARCH');
        return JSON.parse(res.text);
      })
      .then(function (j) {
        var arr = (j && j.data && j.data.ret_data) || [];
        return arr.map(function (b) {
          return { bookId: String(b.book_id), title: b.title, author: b.author, cover: b.thumb_url || '' };
        });
      });
  }


  /* ── 网页正文通道（App 通道返回 Invalid 时用） ──
     番茄 App 正文接口 2026-12-09 起对旧凭据一律回 content:"Invalid"，
     改走 fanqienovel.com 阅读页：段落是私用区字符，靠字体映射表还原。 */
  var FONTMAP = { P: '', T: 'D在主特家军然表场4要只v和6别还g现儿岁此象月3出战工相o男直失世F都平文什VO将真T那当会立些u是十张学气大爱两命全后东性通被1它乐接而感车山公了常以何可话先pi叫轻M士w着变尔快l个说少色里安花远7难师放t报认面道S克地度I好机U民写把万同水新没书电吃像斯5为y白几日教看但第加候作上拉住有法r事应位利你声身国问马女他Y比父xAHNsX边美对所金活回意到z从j知又内因点Q三定8Rb正或夫向德听更得告并本q过记L让打f人就者去原满体做经K走如孩cG给使物最笑部员等受k行一条果动光门头见往自解成处天能于名其发总母的死手入路进心来h时力多开已许d至由很界n小与Z想代么分生口再妈望次西风种带J实情才这E我神格长觉间年眼无不亲关结0友信下却重己老2音字m呢明之前高PB目太e9起稜她也W用方子英每理便四数期中C外样a海们任', id: 'dc027189e0ba4cd' };
  function decodeFont(s) {
    var o = '', len = FONTMAP.T.length;
    for (var i = 0; i < s.length; i++) {
      var ch = s.charAt(i), c = s.charCodeAt(i);
      if (c >= 0xE000 && c <= 0xF8FF) {
        var j = FONTMAP.P.indexOf(ch);
        o += (j >= 0 && j < len) ? FONTMAP.T.charAt(j) : ch;
      } else o += ch;
    }
    return o;
  }
  function webChapter(itemId) {
    var u = 'https://fanqienovel.com/reader/' + itemId;
    return netGet(u, {
      'User-Agent': 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36'
    }, 25000).then(function (res) {
      if (!res.text) throw new Error('WEB_EMPTY ' + (res.status || res.error || ''));
      var html = String(res.text);
      var fid = (html.match(/awesome-font\/c\/([0-9a-f]+)/) || [])[1] || '';
      // 先摘掉 head/style/script：有的章节页没有 <p>，直接去标签会把 @font-face 当成正文
      html = html.replace(/<script[\s\S]*?<\/script>/gi, '')
        .replace(/<style[\s\S]*?<\/style>/gi, '')
        .replace(/<head[\s\S]*?<\/head>/gi, '');
      var mb = html.match(/<body[^>]*>([\s\S]*?)<\/body>/i);
      if (mb) html = mb[1];
      var clean = function (x) {
        return decodeFont(String(x).replace(/<br\s*\/?>/gi, '\n').replace(/<[^>]+>/g, '')
          .replace(/&nbsp;/g, ' ').replace(/&amp;/g, '&').replace(/&lt;/g, '<').replace(/&gt;/g, '>'))
          .replace(/\n{3,}/g, '\n\n').trim();
      };
      var ps = [], re = /<p[^>]*>([\s\S]*?)<\/p>/gi, m;
      while ((m = re.exec(html))) ps.push(clean(m[1]));
      if (!ps.length) {
        var t = html.replace(/<br\s*\/?>/gi, '\n').replace(/<\/?(div|section|article|h[1-6]|li|tr)[^>]*>/gi, '\n');
        ps = t.split('\n').map(clean).filter(function (x) { return x; });
      }
      var out = ps.join('\n');
      if (!out) throw new Error('WEB_NO_TEXT');
      var left = 0;
      for (var q = 0; q < out.length; q++) { var cc = out.charCodeAt(q); if (cc >= 0xE000 && cc <= 0xF8FF) left++; }
      if (left > out.length * 0.15) throw new Error('FONT_ROTATED ' + fid);
      // 网页结构里常混进「目录／上一章／下一章」这类导航行，掐掉过短且无标点的导航
      var junk = /^(目录|上一章|下一章|加入书架|投推荐票|返回书页|番茄小说|免费阅读)$/;
      var lines = out.split('\n').filter(function (x) {
        var s = x.trim();
        return s && !junk.test(s) && !/本章字数|更新时间：|字体已更新/.test(s);
      });
      return { itemId: itemId, text: lines.join('\n'), via: 'web', fontId: fid };

    });
  }

  /* 目录 */
  var catCache = {};          // bookId -> titles（目录一次 194KB，翻章不该重拉）
  var catInflight = {};       // 同一本书并发只发一次

  function catalog(bookId, opts) {
    opts = opts || {};
    if (!opts.noCache && catCache[bookId]) return Promise.resolve(catCache[bookId]);
    if (catInflight[bookId]) return catInflight[bookId];
    var u = 'https://fanqienovel.com/api/reader/directory/detail?bookId=' + bookId;
    var pr = netGet(u, { 'User-Agent': 'Mozilla/5.0' })
      .then(function (res) {
        if (!res.text) throw new Error(res.error || 'EMPTY_CATALOG');
        return JSON.parse(res.text);
      })
      .then(function (j) {
        var d = (j && j.data) || {};
        // ★ chapterListWithVolume 是「卷的数组，每个卷本身又是章的数组」——
        //   不是 [{chapterList:[...]}]。第一版按对象取 chapterList 拿到空，标题全退化成「第N章」。
        var vols = d.chapterListWithVolume || [];
        var titles = [];
        for (var vi = 0; vi < vols.length; vi++) {
          var vol = vols[vi];
          var arr = Array.isArray(vol) ? vol : (vol.chapterList || vol.chapters || []);
          for (var ci = 0; ci < arr.length; ci++) {
            var c = arr[ci] || {};
            var id = c.itemId || c.item_id || '';
            if (!id) continue;
            titles.push({
              itemId: String(id),
              title: c.title || c.chapterTitle || '',
              lock: !!c.isChapterLock,
              needPay: c.needPay || 0
            });
          }
        }
        var ids = d.allItemIds || [];
        if (titles.length !== ids.length) {
          // 兜底：按 allItemIds 顺序，能配上标题就配，配不上用序号
          var byId = {};
          titles.forEach(function (t) { byId[t.itemId] = t; });
          titles = ids.map(function (id, i) {
            var hit = byId[String(id)];
            return hit || { itemId: String(id), title: '第' + (i + 1) + '章', lock: false, needPay: 0 };
          });
        }
        catCache[bookId] = titles;
        delete catInflight[bookId];
        return titles;
      }).catch(function (e) {
        delete catInflight[bookId];
        throw e;
      });
    catInflight[bookId] = pr;
    return pr;
  }

  /* 单章正文：签名 + 解密 */
  var chapterCache = {};      // itemId -> {text,title}
  var cacheOrder = [];        // 简单 LRU，最多 40 章
  var CACHE_MAX = 40;
  var APP_CHANNEL_OK = null;  // null 未验证 / true 可用 / false 已失效

  function remember(r) {
    chapterCache[r.itemId] = { text: r.text };
    cacheOrder.push(r.itemId);
    while (cacheOrder.length > CACHE_MAX) delete chapterCache[cacheOrder.shift()];
    return r;
  }

  function chapter(itemId, opts) {
    opts = opts || {};
    if (!opts.noCache && chapterCache[itemId]) {
      var hit = chapterCache[itemId];
      return Promise.resolve({ itemId: itemId, text: hit.text, cached: true });
    }
    // 网络抖动/上游偶发空响应时自动重试一次，避免整章白屏
    var left = opts.retries == null ? 1 : opts.retries;
    function attemptApp(n) {
      return chapterOnce(itemId, opts).catch(function (e) {
        if (n <= 0) throw e;
        return attemptApp(n - 1);
      });
    }
    // App 通道一旦确认不可用（旧凭据被上游判 Invalid），本轮直接走网页通道，省一次往返
    if (APP_CHANNEL_OK === false) return webChapter(itemId).then(remember);
    return attemptApp(left).then(function (r) {
      if (!r.text || r.text.length < 20 || /^invalid$/i.test(r.text.trim())) {
        APP_CHANNEL_OK = false;
        throw new Error('APP_EMPTY');
      }
      APP_CHANNEL_OK = true;
      return r;
    }).catch(function (e) {
      return webChapter(itemId).then(function (r) {
        r.appError = String((e && e.message) || e);
        return remember(r);
      });
    });
  }

  function chapterOnce(itemId, opts) {
    var host = opts.host || DEFAULTS.host;
    var u = 'https://' + host + '/reading/reader/full/v1/?item_id=' + itemId + '&' + baseQuery();
    return ensureSigner().then(function (okSign) {
      if (!okSign) throw new Error('NO_SIGNER');
      return netGet(u, signHeaders(u));
    })
      .then(function (res) {
        var txt = res.text;
        if (!txt) throw new Error('EMPTY_RESPONSE ' + (res.error || res.status || ''));
        var j = JSON.parse(txt);
        if (j.code !== 0) throw new Error('CODE_' + j.code + ' ' + (j.message || ''));
        var data = j.data || {};
        if (!data.content) throw new Error('NO_CONTENT');
        var raw = b64ToBytes(data.content);
        var key = b64ToBytes(DEFAULTS.contentKey);
        return aesCbcDecrypt(key, key, raw).then(function (plain) {
          // ★ 必须用 TextDecoder 按 UTF-8 解，不能逐字节 String.fromCharCode
          //   （那会把多字节汉字拆成 Latin-1 乱码，实测整章变成「å¤§å®¶å¥½」）
          var html = new TextDecoder('utf-8').decode(plain);
          var body = stripHtml(html);
          chapterCache[itemId] = { text: body };
          cacheOrder.push(itemId);
          while (cacheOrder.length > CACHE_MAX) delete chapterCache[cacheOrder.shift()];
          return { itemId: itemId, text: body, rawLength: raw.length };
        });
      });
  }

  root.FQAPP = {
    config: DEFAULTS,
    search: search,
    catalog: catalog,
    chapter: chapter,
    stripHtml: stripHtml,
    _signHeaders: signHeaders
  };
})(typeof window !== 'undefined' ? window : this);
