/* 红果短剧 · 手机端适配层（大肥猪 · 看视频房）
 *
 * 自给自足：不经过电脑端「请看 / 红果源」，手机上独立完成
 *   搜索 → 分集 → 片源地址 → 解密 → 播放
 *
 * 三个环节各由谁做（别混）：
 *   ① 目录/分集/直链/密钥：本文件 + hg-client.js（纯 JS，含六个签名头的完整实现）
 *   ② 下载/解密/减壳：原生 HG.hgPrepare（要随机写文件 + 几万次 AES，只有原生做得动）
 *   ③ 播放：原生自起的本机端口（带 Range，能拖进度）
 *
 * 为什么把签名放在网页侧：红果的签名算法是一大坨纯 JS（WebCrypto 不够，要自带
 * md5/AES 实现），放在 assets 里能随上游变化单独更新；而解密必须靠原生。
 */
(function () {
  if (window.__hgSource) return;

  const HG_ID = 'hg';
  const HG_NAME = '红果短剧';
  const SCHEME = 'hongguo://';

  // ==================== 原生通道 ====================

  /** 等原生回调：reqId → resolve。超时自己清掉，避免表越长越大。 */
  const waiting = new Map();
  let seq = 0;

  window.__hgDone = function (reqId, payload) {
    const w = waiting.get(String(reqId));
    if (!w) return;
    waiting.delete(String(reqId));
    clearTimeout(w.timer);
    let data;
    try { data = JSON.parse(payload); } catch (e) { data = { status: 0, error: '回调解析失败' }; }
    w.resolve(data);
  };

  function callNative(fn, args, timeoutMs) {
    return new Promise(function (resolve) {
      const api = window.HG;
      if (!api) { resolve({ status: 0, error: '这个版本的原生层还没有红果通道' }); return; }
      const id = String(++seq);
      const timer = setTimeout(function () {
        waiting.delete(id);
        resolve({ status: 0, error: '原生调用超时' });
      }, timeoutMs || 30000);
      waiting.set(id, { resolve: resolve, timer: timer });
      try {
        api[fn].apply(api, [id].concat(args));
      } catch (e) {
        waiting.delete(id);
        clearTimeout(timer);
        resolve({ status: 0, error: String(e && e.message || e) });
      }
    });
  }

  /** 原生 http：签名头必须能带过去，所以不能用页面的 /api-proxy。 */
  function nativeFetch(url, init) {
    init = init || {};
    const headers = init.headers || {};
    let bodyB64 = '';
    if (init.body != null) {
      // 红果的请求体是 UTF-8 JSON；原生层按字节发，所以统一转 base64
      const s = typeof init.body === 'string' ? init.body : String(init.body);
      bodyB64 = btoa(unescape(encodeURIComponent(s)));
    }
    return callNative('hgFetch', [String(url), init.method || 'GET', JSON.stringify(headers), bodyB64],
      init.timeoutMs || 25000).then(function (r) {
      return {
        status: r.status | 0,
        ok: (r.status | 0) >= 200 && (r.status | 0) < 300,
        headers: { get: function () { return null; } },
        text: function () { return Promise.resolve(r.text || ''); },
        json: function () { return Promise.resolve(JSON.parse(r.text || '{}')); }
      };
    });
  }

  // ==================== 把客户端的 fetch 接到原生 ====================
  // hg-client.js 内部只调全局 fetch。手机上不能让它走 WebView 的 fetch：
  // 红果接口要求带自定义签名头且跨域，WebView 会拦。全局换掉，作用域内只此一处。
  const domFetch = window.fetch ? window.fetch.bind(window) : null;
  window.fetch = function (input, init) {
    const u = typeof input === 'string' ? input : (input && input.url) || '';
    // 只接管红果上游；页面自己的 /api/* 与图片仍走原路径
    if (/^https?:\/\/([a-z0-9-]+\.)*(snssdk\.com|fqnovel\.com|fqnovelpic\.com|byteimg\.com)/i.test(u)) {
      return nativeFetch(u, init);
    }
    if (domFetch) return domFetch(input, init);
    return nativeFetch(u, init);
  };

  // ==================== 会话 ====================
  // 签名客户端自己带设备身份（首次会注册），这里只保证单例与失败冷却

  let clientReady = null;
  let clientFailedAt = 0;
  const RETRY_MS = 30000;

  function app() {
    if (!window.HongguoApp) return Promise.reject(new Error('红果客户端未加载'));
    if (clientReady) return Promise.resolve(clientReady);
    if (clientFailedAt && Date.now() - clientFailedAt < RETRY_MS) {
      return Promise.reject(new Error('红果接口冷却中（上次失败，稍后自动重试）'));
    }
    clientReady = window.HongguoApp;
    return Promise.resolve(clientReady);
  }

  function markFailed() { clientFailedAt = Date.now(); }

  // ==================== 形状转换（对齐采集站契约）====================

  function remarkOf(d) {
    const n = Number(d && d.vod_total || 0);
    if (n > 0) return '全' + n + '集';
    return '';
  }

  function toItem(d) {
    return {
      id: String(d.vod_id || ''),
      source: HG_ID,
      sourceName: HG_NAME,
      name: String(d.vod_name || ''),
      sub: '',
      year: '',
      area: '',
      type: '',
      remarks: remarkOf(d),
      pic: String(d.vod_pic || ''),
      score: '',
      blurb: String(d.vod_content || '').slice(0, 200),
      playFrom: '',
      playUrl: ''
    };
  }

  // ==================== 搜索 ====================

  async function search(wd) {
    const kw = String(wd || '').trim();
    if (!kw) return { list: [] };
    const t0 = Date.now();
    try {
      const H = await app();
      // ★ 第一个参数就是关键词字符串，不是对象。
      //   写成 {query:kw} 不会报错，红果会把它 String() 成 "[object Object]"
      //   当关键词去搜 —— 于是返回一堆毫不相干的剧，界面看着「有结果」。
      //   这个坑只有真机能抓到（Node 里同样错着也能出结果，因为两边都错得一致）。
      const r = await H.fetchAppSearchPage(kw, { offset: 0 });
      const rows = Array.isArray(r.list) ? r.list : [];
      const list = rows.map(toItem).filter(function (x) { return x.id && x.name; });
      return { ok: true, list: list, ms: Date.now() - t0 };
    } catch (e) {
      markFailed();
      // 失败必须把原因带回去：只报「空」会让用户以为是没这部剧
      return { ok: false, list: [], ms: Date.now() - t0, error: String(e && e.message || e) };
    }
  }

  // ==================== 分集 ====================

  async function detail(sid) {
    const id = String(sid || '').trim();
    if (!id) return { sources: [] };
    const H = await app();
    const d = await H.fetchAppDetailRaw(id);
    const vids = Array.isArray(d.video_list) ? d.video_list : [];
    const eps = [];
    vids.forEach(function (v, i) {
      const vid = String(v.vid || '');
      if (!vid) return;
      const idx = Number(v.vid_index || (i + 1));
      eps.push({
        name: '第' + idx + '集',
        url: SCHEME + vid,
        // 顺手记下时长：片源过期重取时要用它判断是不是同一集
        duration: Number(v.duration || 0)
      });
    });
    if (!eps.length) return { sources: [] };
    return {
      item: {
        id: id,
        source: HG_ID,
        sourceName: HG_NAME,
        name: String(d.series_title || d.title || ''),
        remarks: remarkOf({ vod_total: vids.length }),
        pic: String(d.series_cover || d.cover || ''),
        blurb: String(d.series_intro || d.abstract || '').slice(0, 400)
      },
      sources: [{ source: HG_ID, sourceName: HG_NAME, flag: '红果', episodes: eps }]
    };
  }

  // ==================== 播放准备（原生解密）====================

  /** 已备好的集：vid → { playUrl, size }。切回上一集不必重解。 */
  const ready = new Map();

  /** 从响应里挑出所有可用直链：主线路 + 备用线路，去重保序。 */
  function urlsOf(info) {
    const out = [];
    const push = function (u) {
      u = String(u || '');
      if (u && out.indexOf(u) < 0) out.push(u);
    };
    push(info && info.url);
    const vs = (info && info.variants) || [];
    for (let i = 0; i < vs.length; i++) push(vs[i] && vs[i].url);
    return out;
  }

  /** 换线路重试有意义吗：403/404 是 CDN 节点拒绝，换一条就行；密钥错换线路没用。 */
  function retryable(msg) {
    return /HTTP (403|404|410|502|503|504)|下载不完整|超时|timeout|重置/i.test(String(msg || ''));
  }

  async function prepare(vid) {
    const key = String(vid || '');
    if (!key) throw new Error('缺少分集编号');
    const hit = ready.get(key);
    if (hit) return hit;

    const H = await app();
    let info = await H.fetchAppPlayUrl(key, {});
    if (!info || !info.url) throw new Error('这一集没有拿到片源地址');
    if (!info.contentKey) throw new Error('这一集没有拿到内容密钥（付费或下架集）');

    // ★ 红果给的主线路（v5-se2-…qznovelvod.com）对新上线的集常常直接 403，
    //   而同一部剧的备用线路（v81-reading-video-…）是通的 —— 只请求第一条
    //   就会表现成「第 1 集能看，第 2 集起全部失败」。所以按顺序换线路试。
    //   片源地址带时效签名，所以每次都要现取，不能缓存 URL。
    let lastErr = '';
    for (let round = 0; round < 2; round++) {
      const list = urlsOf(info);
      for (let i = 0; i < list.length; i++) {
        // 一集 6MB 上下，下载 + 解密在手机上通常 10~25 秒；给足 90 秒再判超时
        const r = await callNative('hgPrepare',
          [list[i], String(info.contentKey), String(info.userAgent || ''), String(info.referer || '')],
          90000);
        if (r && r.ok && r.playUrl) {
          const out = {
            playUrl: r.playUrl, size: r.size | 0, ms: r.ms | 0,
            quality: info.quality || '', codec: info.codec || ''
          };
          ready.set(key, out);
          return out;
        }
        lastErr = (r && r.error) || '解密失败';
        if (!retryable(lastErr)) throw new Error(lastErr);
      }
      // 两条都不通：可能是地址整体过期，刷新模型再拿一次（客户端内部有 5 分钟模型缓存）
      if (round === 0) {
        try { info = await H.fetchAppPlayUrl(key, { refreshModel: true }); } catch (e) { }
        if (!info || !info.url) break;
      }
    }
    throw new Error(lastErr || '片源下载失败');
  }


  // ==================== 首页推荐（红果书城榜单）====================
  // 走官方 bookmall/cell/change，三个榜：推荐 / 热播 / 新剧。
  // 榜单接口每次只回 10 条，够做首页；同一条出现在多榜时只留在第一个榜里。

  const FEEDS = [
    { key: 'rec', title: '为你推荐', sub: 'comic_series_hot_rank' },
    { key: 'hot', title: '正在热播', sub: 'comic_series_hot_play' },
    { key: 'new', title: '新剧上线', sub: 'comic_series_new_rank' }
  ];
  const RANK_CELL = '7470092475068071998';
  let feedCache = null;
  const FEED_TTL = 10 * 60 * 1000;

  function uuid() {
    function rnd() { return Math.floor((1 + Math.random()) * 0x10000).toString(16).slice(1); }
    return rnd() + rnd() + '-' + rnd() + '-' + rnd() + '-' + rnd() + '-' + rnd() + rnd() + rnd();
  }

  function feedItem(v) {
    const sid = String(v.series_id || v.book_id || '');
    if (!/^\d{8,}$/.test(sid)) return null;
    const name = String(v.title || v.series_title || '').trim();
    if (!name) return null;
    const eps = Number(v.episode_cnt || 0);
    return {
      id: sid, source: HG_ID, sourceName: HG_NAME, name: name,
      sub: '', year: '', area: '', type: String(v.category || ''),
      remarks: eps > 0 ? '全' + eps + '集' : '',
      pic: String(v.cover || '').replace(/^http:/, 'https:'),
      score: '', blurb: String(v.video_desc || v.series_intro || '').slice(0, 160),
      playFrom: '', playUrl: ''
    };
  }

  async function recommend(force) {
    if (!force && feedCache && Date.now() - feedCache.t < FEED_TTL) return feedCache.v;
    const H = await app();
    const seen = new Set();
    const rows = [];
    for (const b of FEEDS) {
      const q = {
        cell_id: RANK_CELL, tab_type: '26', client_req_type: '2', client_template: '2',
        screen_width_px: '1350', selected_items: 'comic_series_rank',
        sub_selected_items: b.sub, session_uuid: uuid()
      };
      let list = [];
      try {
        const r = await H.fetchAppDiscoveryRaw('/reading/bookapi/bookmall/cell/change/v', q);
        const cells = (r.data && r.data.cell_view && r.data.cell_view.cell_data) || [];
        for (const c of cells) {
          const arr = Array.isArray(c.video_data) ? c.video_data : [];
          for (const v of arr) {
            const it = feedItem(v);
            if (!it || seen.has(it.id)) continue;
            seen.add(it.id);
            list.push(it);
          }
        }
      } catch (e) {
        if (b.key === 'rec') throw e;
      }
      if (list.length) rows.push({ key: b.key, title: b.title, items: list });
    }
    const out = { ok: true, rows: rows, heroes: (rows[0] ? rows[0].items.slice(0, 4) : []) };
    feedCache = { t: Date.now(), v: out };
    return out;
  }

  // ==================== 对外接口 ====================

  window.__hgSource = {
    id: HG_ID,
    name: HG_NAME,
    scheme: SCHEME,
    search: search,
    detail: detail,
    recommend: recommend,
    prepare: prepare,
    /** 判定某个地址是不是红果的 */
    owns: function (u) { return String(u || '').indexOf(SCHEME) === 0; },
    vidOf: function (u) { return String(u || '').replace(SCHEME, ''); },
    /** 清理已解密的缓存（清理房间会调） */
    clear: function () {
      ready.clear();
      const api = window.HG;
      if (api && api.hgClear) { try { api.hgClear(); } catch (e) { } }
    },
    usage: function () {
      const api = window.HG;
      if (!api || !api.hgUsage) return { files: 0, bytes: 0 };
      try { return JSON.parse(api.hgUsage()); } catch (e) { return { files: 0, bytes: 0 }; }
    },
    /** 人读的缓存占用文案；没占用时返回空串，界面上不用显示。 */
    usageText: function () {
      const u = this.usage();
      if (!u || !u.bytes) return '';
      const mb = u.bytes / 1048576;
      const size = mb >= 1024 ? (mb / 1024).toFixed(1) + 'GB' : Math.round(mb) + 'MB';
      return '已缓存 ' + (u.files || 0) + ' 集 · ' + size;
    }
  };
})();
