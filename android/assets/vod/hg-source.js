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

  /** 「仅 Wi‑Fi」时在移动数据下拒绝联网；拿不到网络类型时放行，避免旧壳误伤。 */
  function netBlocked() {
    try { return !!(window.__dfzNetAllowed && !window.__dfzNetAllowed()); } catch (e) { return false; }
  }
  function assertNet() {
    if (netBlocked()) throw new Error('已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi');
  }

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

  async function search(wd, opt) {
    const kw = String(wd || '').trim();
    if (!kw) return { list: [] };
    if (netBlocked()) return { ok: false, list: [], ms: 0, error: '已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi' };
    const t0 = Date.now();
    // 系列剧一季一个 series_id，同名搜索第一页常常只给 8~10 个；
    // 要凑齐十几季得顺着 cursor 再翻一两页（万妖图录传就到第 15 季）。
    const pages = Math.max(1, Math.min(3, Number(opt && opt.pages) || 1));
    try {
      const H = await app();
      // ★ 第一个参数就是关键词字符串，不是对象。
      //   写成 {query:kw} 不会报错，红果会把它 String() 成 "[object Object]"
      //   当关键词去搜 —— 于是返回一堆毫不相干的剧，界面看着「有结果」。
      //   这个坑只有真机能抓到（Node 里同样错着也能出结果，因为两边都错得一致）。
      const out = [], seen = {};
      let cursor = { offset: 0 };
      for (let p = 0; p < pages; p++) {
        const r = await H.fetchAppSearchPage(kw, cursor);
        const rows = Array.isArray(r.list) ? r.list : [];
        rows.forEach(function (x) {
          const it = toItem(x);
          if (!it.id || !it.name || seen[it.id]) return;
          seen[it.id] = 1;
          out.push(it);
        });
        if (!r.hasMore || !r.cursor) break;
        cursor = r.cursor;
        if (!cursor.offset) break;
      }
      return { ok: true, list: out, ms: Date.now() - t0 };
    } catch (e) {
      markFailed();
      // 失败必须把原因带回去：只报「空」会让用户以为是没这部剧
      return { ok: false, list: [], ms: Date.now() - t0, error: String(e && e.message || e) };
    }
  }

  /** 红果原始详情：系列面板要 season_index / related_album_id / 热度这些字段，
   *  detail() 只留下采集站契约里的 item，不够用。 */
  async function rawDetail(sid) {
    const id = String(sid || '').trim();
    if (!id) throw new Error('缺少 ID');
    assertNet();
    const H = await app();
    return H.fetchAppDetailRaw(id);
  }

  // ==================== 分集 ====================

  async function detail(sid) {
    const id = String(sid || '').trim();
    if (!id) return { sources: [] };
    assertNet();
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
        blurb: String(d.abstract || d.series_intro || '').slice(0, 400)
      },
      sources: [{ source: HG_ID, sourceName: HG_NAME, flag: '红果', episodes: eps }]
    };
  }

  // ==================== 播放准备（原生解密）====================

  /** 已备好的集：vid → { playUrl, size }。切回上一集不必重解。 */
  const ready = new Map();

  /** vid→contentKey 持久缓存：contentKey 是这一集的固定内容密钥，跨进程稳定。
      冷启动后磁盘成品还在时，拿它直接问原生要播放地址（hgCached），
      省掉「取直链」那一两个签名接口往返，起播快一大截。 */
  const CK_K = 'dfz_hg_ck_v1';
  let ckCache = null;
  function ckRead() {
    if (ckCache) return ckCache;
    try { ckCache = JSON.parse(localStorage.getItem(CK_K) || '{}'); } catch (e) { ckCache = {}; }
    return ckCache;
  }
  function ckPut(vid, ck) {
    if (!vid || !ck) return;
    const c = ckRead();
    c[vid] = ck;
    const ks = Object.keys(c);
    while (ks.length > 300) delete c[ks.shift()];
    try { localStorage.setItem(CK_K, JSON.stringify(c)); } catch (e) { }
  }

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

  /** 同一集正在解时，预载和起播共用同一个任务，别让手机同时下两份 6MB。 */
  const preparing = new Map();

  /** 这一集解好的成品还在不在磁盘上（不触发下载）。给开屏片单挑目标用。 */
  function isCached(vid) {
    try {
      const key = String(vid || '');
      if (!key) return false;
      if (ready.has(key)) return true;
      const ck = ckRead()[key];
      if (!ck || !window.HG || !window.HG.hgCached) return false;
      return !!window.HG.hgCached(ck);
    } catch (e) { return false; }
  }

  async function prepare(vid, force, fg) {
    const key = String(vid || '');
    if (!key) throw new Error('缺少分集编号');
    // force：原生说这一集卡住/放不了，缓存和磁盘成品都别信，重新取直链重解
    if (force) {
      ready.delete(key);
      try {
        const ck = ckRead();
        if (ck[key]) { delete ck[key]; localStorage.setItem(CK_K, JSON.stringify(ck)); }
      } catch (e) {}
      const task0 = prepareNow(key, fg);
      preparing.set(key, task0);
      try { return await task0; } finally { if (preparing.get(key) === task0) preparing.delete(key); }
    }
    const hit = ready.get(key);
    if (hit) {
      // 缓存的播放地址背后文件可能已被磁盘清理，复用前问原生一句，不在就重解（否则黑屏 404）
      let alive = true;
      try { if (window.HG && window.HG.hgAlive) alive = window.HG.hgAlive(hit.playUrl); } catch (e) {}
      if (alive) return hit;
      ready.delete(key);
    }
    const old = preparing.get(key);
    if (old) return old;
    // 磁盘成品还在（上次解过）：直接拿地址，不走网络取直链
    const ck = ckRead()[key];
    if (ck && window.HG && window.HG.hgCached) {
      try {
        const u = window.HG.hgCached(ck);
        if (u) {
          const out = { playUrl: u, size: 0, ms: 0, quality: '', codec: '' };
          ready.set(key, out);
          return out;
        }
      } catch (e) { }
    }
    const task = prepareNow(key, fg);
    preparing.set(key, task);
    try { return await task; } finally { if (preparing.get(key) === task) preparing.delete(key); }
  }

  async function prepareNow(key, fg) {
    assertNet();
    const H = await app();
    // ★ 带上 includeFallback：主接口（multi_video_model）这批剧只给 H.265，
    //   而这台机器（小米 Android 10 / libmmparser）一碰 H.265 的 fragmented mp4
    //   就直接 SIGSEGV，media.extractor 死掉、播放器整屏白且不出错。
    //   fallback_api 那条带 codec_type=1，能拿到 H.264 档，下面挑档会优先选它。
    let info = await H.fetchAppPlayUrl(key);
    if (!info || !info.url) throw new Error('这一集没有拿到片源地址');
    // 挑片源：兼容性第一（H.264），然后在体积预算内挑最大的一档。
    //   红果一集 1080p 常常 15~32MB，单连接 1.5MB/s 要下 10~20 秒 —— 这是
    //   冷启动慢的主要原因，不是解码也不是起播。720p 一般 4~9MB，同一集
    //   两三秒就够，6.7 寸屏上看不出差别；同时磁盘占用也小一半以上。
    try {
      const cap = 6 * 1024 * 1024;
      const vs = (Array.isArray(info.variants) ? info.variants : [])
        .filter(function (v) { return v && v.url && v.contentKey; });
      // 1080p 的 H.265 只有硬解扛得住，软解一定卡死；有小档就别挑 1080p
      const is1080 = function (v) { return /1080/.test(String((v && v.quality) || '')); };
      const isH264 = function (v) {
        const c = String((v && v.codec) || '').toLowerCase();
        return /^(h264|avc|avc1)$/.test(c) || (!c && /^(mp4|mpeg)$/i.test(String((v && v.vtype) || '')));
      };
      const sized = vs.filter(function (v) { return Number(v.mediaBytes) > 0; });
      let pool = sized.length ? sized : vs;
      const only264 = pool.filter(isH264);
      if (only264.length) pool = only264;
      // 一行 H.264 都没有（红果现在就是全 H.265）：软解 1080p 跑不动，
      // 直接挑 360~540 那两档，画面够看、解码和下载都跟得上
      const allHevc = pool.length > 0 && !only264.length && pool.every(function (v) {
        return /hevc|h265|hvc1|hev1|bytevc1/i.test(String((v && v.codec) || ''));
      });
      if (allHevc) {
        // 同一清晰度常常重复出现（两条一样的档）：按清晰度去重，留体积最小的那条，
        // 再按体积排一次。别按「最小 N 条」硬裁 —— 那样会把 720p 整档裁掉，
        // 结果明明有 720p 却挑了 540p。
        const byQ = {};
        pool.forEach(function (v) {
          const q = String((v && v.quality) || '');
          const b = Number(v && v.mediaBytes) || 0;
          if (!byQ[q] || b < Number(byQ[q].mediaBytes || 0)) byQ[q] = v;
        });
        pool = Object.keys(byQ).map(function (q) { return byQ[q]; });
      }
      const no1080 = pool.filter(function (v) { return !is1080(v); });
      if (no1080.length) pool = no1080;
      // ★ 挑档策略（2026-12-08）：8 路并发之后带宽够用了，不再一味挑最小档。
      //   720p 一集 6~10MB，实测 1.5 秒上下就能到盘，画质比 360p 明显清楚；
      //   1080p 只在这部剧没有别的档时才用（HEVC 1080p 硬解最容易配置失败）。
      const qnum = function (v) {
        const q = String((v && v.quality) || '').toLowerCase();
        if (/1080|fhd/.test(q)) return 1080;
        if (/720|hd/.test(q)) return 720;
        if (/540/.test(q)) return 540;
        if (/480/.test(q)) return 480;
        if (/360|sd/.test(q)) return 360;
        return Number(v && v.mediaBytes) ? 480 : 720;   // 没标清晰度的按中等算
      };
      let pick = null;
      if (pool.length && !window.__HG_NOPICK) {
        const ok720 = pool.filter(function (v) { return qnum(v) === 720 && Number(v.mediaBytes) > 0 && Number(v.mediaBytes) <= 12 * 1024 * 1024; })
          .sort(function (a, b) { return Number(a.mediaBytes) - Number(b.mediaBytes); });
        const ok540 = pool.filter(function (v) { return qnum(v) <= 540 && Number(v.mediaBytes) > 0; })
          .sort(function (a, b) { return qnum(b) - qnum(a); });
        const smallest = pool.slice().sort(function (a, b) {
          return (Number(a.mediaBytes) || 0) - (Number(b.mediaBytes) || 0);
        });
        // 720p（体积优先挑同一清晰度里最小的）→ 540/480/360 里最高的 → 最小的
        pick = ok720[0] || ok540[0] || smallest[0];
      }
      if (pick && pick.url && pick.url !== info.url) {
        info = Object.assign({}, info, {
          url: pick.url, contentKey: pick.contentKey, codec: pick.codec || 'h264',
          quality: pick.quality || info.quality, mediaBytes: pick.mediaBytes,
          userAgent: pick.userAgent || info.userAgent,
          referer: pick.referer || info.referer
        });
      }
      try {
        if (window.__HG_NOPICK) console.log('[dl] pick default ' + (info.quality || '?'));
        else console.log('[dl] pick ' + (info.quality || '?') + ' ' +
          Math.round((Number(info.mediaBytes) || 0) / 1048576) + 'MB / 候选 ' +
          vs.map(function (v) { return (v.quality || '?') + ':' + Math.round((Number(v.mediaBytes) || 0) / 1048576); }).join(' '));
      } catch (e) { }
    } catch (e) { }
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
          [list[i], String(info.contentKey), String(info.userAgent || ''), String(info.referer || ''),
            fg ? '1' : ''],
          90000);
        if (r && r.ok && r.playUrl) {
          const out = {
            playUrl: r.playUrl, size: r.size | 0, ms: r.ms | 0,
            quality: info.quality || '', codec: info.codec || ''
          };
          ckPut(key, String(info.contentKey));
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
  const FEED_DISK = 'dfz_hg_feed_v1';
  function feedDiskRead() {
    try {
      const o = JSON.parse(localStorage.getItem(FEED_DISK) || 'null');
      if (o && o.v && Array.isArray(o.v.rows) && Date.now() - (o.t || 0) < 24 * 3600 * 1000) return o;
    } catch (e) { }
    return null;
  }
  let feedCache = feedDiskRead();
  const FEED_TTL = 10 * 60 * 1000;

  function uuid() {
    function rnd() { return Math.floor((1 + Math.random()) * 0x10000).toString(16).slice(1); }
    return rnd() + rnd() + '-' + rnd() + '-' + rnd() + '-' + rnd() + '-' + rnd() + rnd() + rnd();
  }

  function feedItem(v) {
    if (false) {
      try {
        console.log('[t] ' + JSON.stringify({
          n: String(v.title || '').slice(0, 12), ct: v.content_type, uv: v.use_video_model,
          vp: v.video_platform, vertical: v.vertical,
          cs: (v.category_schema || []).map(function (x) { return String(x && (x.name || x.title || x.text) || x); }).join('/'),
          hc: !!v.horiz_cover, dur: v.duration, ec: v.episode_cnt, ri: (v.recommend_info && Object.keys(v.recommend_info)) || 0
        }).slice(0, 320));
      } catch (e) { }
    }
    const sid = String(v.series_id || v.book_id || '');
    if (!/^\d{8,}$/.test(sid)) return null;
    const name = String(v.title || v.series_title || '').trim();
    if (!name) return null;
    const eps = Number(v.episode_cnt || 0);
    // 榜单条目自带「新剧 / 爆剧」角标，排序时给新剧加权（看着比按热度排更活）
    const tag = String((v.tag_info && v.tag_info.text) || '');
    return {
      id: sid, source: HG_ID, sourceName: HG_NAME, name: name,
      sub: '', year: '', area: '', type: String(v.category || ''),
      remarks: eps > 0 ? '全' + eps + '集' : '',
      pic: String(v.cover || '').replace(/^http:/, 'https:'),
      score: String(v.score || ''),
      // 红果没有单独给「收藏数」，播放量就是它的热度口径，评分当质量分
      heat: Number(v.play_cnt || 0),
      total: eps,
      isNew: /新剧/.test(tag),
      blurb: String(v.series_intro || v.video_desc || '').slice(0, 160),
      // 题材树（灾难/玄幻/甜宠…）与主演，前端用来分类和过滤
      tags: (Array.isArray(v.category_schema) ? v.category_schema : [])
        .map(function (x) { return String((x && (x.name || x.title)) || ''); })
        .filter(Boolean),
      actor: String(v.sub_title || '').split('·').pop() || '',
      playFrom: '', playUrl: ''
    };
  }

  /** 题库式扩池：按题材关键词搜一批短剧，转成刷剧用的条目。
   *  榜单一次只给 30 部，天天同一批；靠这个把池子做到几百部，
   *  再配合「今天刷过的不再出现」，每次打开才会是新的。 */
  async function feedSearch(kw, pages) {
    const r = await search(kw, { pages: pages || 2 });
    const list = (r && r.list) || [];
    const out = [];
    list.forEach(function (x) {
      if (!x || !x.id || !x.name) return;
      const m = String(x.remarks || '').match(/全\s*(\d+)\s*集/);
      out.push({
        id: String(x.id), source: HG_ID, sourceName: HG_NAME, name: x.name,
        sub: '', year: '', area: '', type: x.type || '',
        remarks: x.remarks || '',
        pic: x.pic || '',
        score: '',
        heat: 0,
        total: m ? Number(m[1]) : 0,
        isNew: false,
        blurb: x.blurb || '',
        playFrom: '', playUrl: ''
      });
    });
    return out;
  }

  let feedPromise = null;

  function recommend(force) {
    if (!force && feedCache && Date.now() - feedCache.t < FEED_TTL) return Promise.resolve(feedCache.v);
    if (!force && feedCache && feedCache.v) {
      // 有旧盘就先上桌，后台悄悄换新的：冷启动不再盯着转圈等三个榜
      if (!feedPromise) {
        const bg = recommendNow(true);
        feedPromise = bg;
        bg.then(function () { if (feedPromise === bg) feedPromise = null; },
          function () { if (feedPromise === bg) feedPromise = null; });
      }
      return Promise.resolve(feedCache.v);
    }
    if (!force && feedPromise) return feedPromise;   // 进场预热和推荐板同时要，共用一次请求
    const task = recommendNow(force);
    if (!force) {
      feedPromise = task;
      task.then(function () { if (feedPromise === task) feedPromise = null; },
        function () { if (feedPromise === task) feedPromise = null; });
    }
    return task;
  }

  async function recommendNow(force) {
    assertNet();
    const H = await app();
    // 三个榜并行拉：以前串行 for，一个榜一秒三个榜就三秒，冷启动干等。
    // Promise.all 保持 FEEDS 顺序，去重仍按「推荐→热播→新剧」的优先级。
    const perFeed = await Promise.all(FEEDS.map(async function (b) {
      const q = {
        cell_id: RANK_CELL, tab_type: '26', client_req_type: '2', client_template: '2',
        screen_width_px: '1350', selected_items: 'comic_series_rank',
        sub_selected_items: b.sub, session_uuid: uuid()
      };
      const list = [];
      try {
        const r = await H.fetchAppDiscoveryRaw('/reading/bookapi/bookmall/cell/change/v', q);
        const cells = (r.data && r.data.cell_view && r.data.cell_view.cell_data) || [];
        for (const c of cells) {
          const arr = Array.isArray(c.video_data) ? c.video_data : [];
          for (const v of arr) {
            const it = feedItem(v);
            if (it) list.push(it);
          }
        }
      } catch (e) {
        if (b.key === 'rec') throw e;
      }
      return { key: b.key, title: b.title, items: list };
    }));
    const seen = new Set();
    const rows = [];
    for (const f of perFeed) {
      const list = [];
      for (const it of f.items) {
        if (seen.has(it.id)) continue;
        seen.add(it.id);
        list.push(it);
      }
      if (list.length) rows.push({ key: f.key, title: f.title, items: list });
    }
    const out = { ok: true, rows: rows, heroes: (rows[0] ? rows[0].items.slice(0, 4) : []) };
    feedCache = { t: Date.now(), v: out };
    try { localStorage.setItem(FEED_DISK, JSON.stringify({ t: feedCache.t, v: out })); } catch (e) { }
    return out;
  }

  // ==================== 弹幕（红果官方按时间轴给的评论流） ====================

  /** 一集的弹幕：官方接口一次只给 30 秒窗口，这里按窗口滚完整集。 */
  async function danmaku(url, durationMs) {
    const m = /^hongguo:\d{10,30}:\d{10,30}$/.exec(String(url || ''));
    if (!m) return { ok: false, error: '不是红果分集' };
    if (netBlocked()) return { ok: false, error: '已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi' };
    let H;
    try { H = await app(); } catch (e) { return { ok: false, error: String(e && e.message || e) }; }
    if (!H.fetchAppDanmakuPage) return { ok: false, error: '客户端不支持弹幕' };
    const total = Math.max(30000, Math.min(Number(durationMs) || 240000, 900000));
    const out = [], seen = new Set();
    let s = 0, fails = 0, lastErr = '';
    while (s < total) {
      try {
        const r = await H.fetchAppDanmakuPage(url, s, total);
        const arr = (r && r.items) || [];
        for (const it of arr) {
          if (!it || !it.id || seen.has(it.id)) continue;
          seen.add(it.id);
          out.push({ t: it.timeMs | 0, x: String(it.text || '') });
        }
        s += 30000;
        fails = 0;
      } catch (e) {
        // 红果这个口子偶尔回 1001/超时，同一个窗口重试两次再放弃
        lastErr = (e && e.code ? e.code + ' ' : '') + String(e && e.message || e);
        if (out.length) break;          // 已经拿到一部分，够用了
        if (++fails >= 3) return { ok: false, error: lastErr };
        await new Promise(r => setTimeout(r, 700));
      }
    }
    out.sort((a, b) => a.t - b.t);
    return { ok: true, items: out };
  }

  // ==================== 对外接口 ====================

  window.__hgCachedVid = isCached;
  /** 把这一集钉住（缓存淘汰不删它）。开屏片单的目标用它。 */
  window.__hgKeepVid = function (vid) {
    try {
      const ck = ckRead()[String(vid || '')];
      if (ck && window.HG && window.HG.hgBootKeep) window.HG.hgBootKeep(ck);
    } catch (e) { }
  };
  window.__hgSource = {
    id: HG_ID,
    name: HG_NAME,
    scheme: SCHEME,
    search: search,
    detail: detail,
    raw: rawDetail,
    recommend: recommend,
    feedSearch: feedSearch,
    prepare: prepare,
    isCached: isCached,
    danmaku: danmaku,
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
