/* 大肥猪 · 音乐房（由电脑端 server.mjs 移植，逻辑一致） */
const UA = 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/144.0.0.0 Safari/537.36';
/* ───────────────────────── 基础工具 ───────────────────────── */

const cache = new Map();
const TTL = {
  search: 10 * 60 * 1000,
  playlist: 30 * 60 * 1000,
  toplist: 60 * 60 * 1000,
  home: 20 * 60 * 1000,
  lyric: 6 * 60 * 60 * 1000,
  url: 8 * 60 * 1000,
  artist: 30 * 60 * 1000,
  comments: 10 * 60 * 1000,
  kwUrl: 4 * 60 * 1000,
};

function cacheGet(key) {
  const item = cache.get(key);
  if (!item) return null;
  if (item.expires < Date.now()) { cache.delete(key); return null; }
  return item.value;
}
function cacheSet(key, value, ttl) {
  if (cache.size > 500) {
    const now = Date.now();
    for (const [k, v] of cache) if (v.expires < now) cache.delete(k);
    if (cache.size > 500) cache.delete(cache.keys().next().value);
  }
  cache.set(key, { value, expires: Date.now() + (ttl || 60000) });
}

class ApiError extends Error {
  constructor(status, message, extra = {}) {
    super(message);
    this.status = status;
    this.extra = extra;
  }
}

async function httpGet(url, headers = {}, timeout = 12000) {
  const res = await nf(url, {
    headers: { 'User-Agent': UA, 'Accept': '*/*', 'Accept-Language': 'zh-CN,zh;q=0.9', ...headers },
    redirect: 'follow',
  });
  return { status: res.status, text: await res.text() };
}

const NE = 'https://music.163.com';
const NE_HEADERS = {
  'Referer': 'https://music.163.com/',
  'Cookie': 'os=pc; appver=8.9.0; _iuqxldmzr_=32',
};
let neCooldownUntil = 0;
let neFailStreak = 0;

async function ne(pathname, ttl) {
  const key = 'ne:' + pathname;
  const hit = cacheGet(key);
  if (hit) return hit;
  const now = Date.now();
  if (now < neCooldownUntil) {
    throw new ApiError(429, '接口冷却中，请稍后再试', {
      retryAfter: Math.ceil((neCooldownUntil - now) / 1000),
    });
  }
  let r;
  try {
    r = await httpGet(NE + pathname, NE_HEADERS);
  } catch (e) {
    throw new ApiError(502, '网络请求失败', { detail: String(e.message || e) });
  }
  if (!r.text) throw new ApiError(502, '服务返回空响应');
  let data;
  try { data = JSON.parse(r.text); } catch { throw new ApiError(502, '服务返回格式异常'); }
  if (data.code === -462 || data.code === 406) {
    neFailStreak += 1;
    // 连续触发时指数退避，最长 15 分钟，避免越试越被封
    const cool = Math.min(45 * 1000 * Math.pow(2, neFailStreak - 1), 15 * 60 * 1000);
    neCooldownUntil = Date.now() + cool;
    throw new ApiError(429, '请求过于频繁，请稍后再试', { retryAfter: Math.round(cool / 1000) });
  }
  neFailStreak = 0;
  cacheSet(key, data, ttl);
  return data;
}

/* ───────────────────────── 归一化 ───────────────────────── */

function httpsUrl(u) {
  return u ? String(u).replace(/^http:\/\//, 'https://') : '';
}
function imgSize(u, px) {
  const s = httpsUrl(u);
  if (!s) return '';
  if (!/music\.126\.net/.test(s)) return s;
  return s + (s.includes('?') ? '&' : '?') + 'param=' + px + 'y' + px;
}
/* 榜单/歌单名里不允许出现音源品牌字样 */
function cleanName(n) {
  return String(n || '').replace(/^网易云\s*/, '').replace(/^酷我\s*/, '').trim();
}

function normSong(s, coverHint) {
  if (!s) return null;
  const album = s.album || s.al || {};
  const artists = s.artists || s.ar || [];
  const cover = imgSize(album.picUrl || album.img1v1Url || s.picUrl || coverHint || '', 500);
  return {
    id: String(s.id ?? s.songId ?? ''),
    source: 'netease',
    name: s.name || '',
    artists: artists.map(a => ({ id: String(a.id || ''), name: a.name || '' })),
    album: { id: String(album.id || ''), name: album.name || '' },
    cover,
    duration: Number(s.duration || s.dt || 0),
    fee: Number(s.fee || 0),
  };
}
function normNeteasePlaylist(p, withTracks) {
  return {
    id: String(p.id),
    source: 'netease',
    type: 'playlist',
    name: p.name || '',
    cover: imgSize(p.coverImgUrl || p.picUrl || '', 500),
    playCount: Number(p.playCount || 0),
    trackCount: Number(p.trackCount || 0),
    updateFrequency: p.updateFrequency || '',
    creator: p.creator ? { nickname: p.creator.nickname || '', avatar: httpsUrl(p.creator.avatarUrl || '') } : null,
    description: (p.description || '').slice(0, 400),
    tracks: withTracks ? (p.tracks || []).map(x => normSong(x)).filter(Boolean) : undefined,
  };
}

/* ───────────────────────── 酷我 ───────────────────────── */

const KW_HEADERS = { 'Referer': 'http://www.kuwo.cn/', 'Cookie': 'kw_id=lingting-web' };
const KW_COVER = 'http://img2.kuwo.cn/star/albumcover/';

/* 酷我图片在部分浏览器里会挂起（https 尤甚），统一走本地代理 */
const IMG_HOST_RE = /(^|\.)(kuwo\.cn|126\.net)$/i;
function imgProxy(u) {
  if (!u) return '';
  const raw = String(u);
  if (raw.indexOf('/api/img?') === 0) return raw;   // 已经是代理地址，别套第二层
  const full = raw.replace(/^http:\/\//, 'https://');
  return '/api/img?src=' + encodeURIComponent(full);
}
function kwCover(short) {
  if (!short) return '';
  return imgProxy(KW_COVER + String(short).replace(/^\//, ''));
}

function normKuwoSearchSong(it) {
  const rid = String(it.DC_TARGETID || it.MUSICRID || '').replace(/^MUSIC_/, '');
  if (!rid) return null;
  return {
    id: rid,
    source: 'kuwo',
    name: (it.SONGNAME || it.NAME || '').replace(/&nbsp;/g, ' ').trim(),
    artists: [{ id: String(it.ARTISTID || ''), name: (it.ARTIST || '').replace(/&nbsp;/g, ' ').trim() }],
    album: { id: String(it.ALBUMID || ''), name: (it.ALBUM || '').replace(/&nbsp;/g, ' ').trim() },
    cover: kwCover(it.web_albumpic_short),
    duration: Number(it.DURATION || 0) * 1000,
    fee: 0,
  };
}

async function kuwoSearch(keyword, limit = 20, offset = 0) {
  const key = `kw:search:${keyword}:${limit}:${offset}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const url = 'http://search.kuwo.cn/r.s?client=kt&all=' + encodeURIComponent(keyword) +
    '&pn=' + Math.floor(offset / limit) + '&rn=' + limit +
    '&uid=0&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&neww=1&ft=music&cluster=0' +
    '&strategy=2012&encoding=utf8&rformat=json&ver2=1&mobi=1';
  const r = await httpGet(url, KW_HEADERS, 10000);
  let data;
  try { data = JSON.parse(r.text); } catch { throw new ApiError(502, '酷我搜索返回异常'); }
  const songs = ((data.abslist || []).map(normKuwoSearchSong).filter(Boolean));
  const result = { songs, total: Number(data.TOTAL || songs.length), source: 'kuwo' };
  cacheSet(key, result, TTL.search);
  return result;
}

const KW_BANGS = [
  { id: '16', name: '热歌榜', desc: '人气最旺的热门单曲' },
  { id: '93', name: '飙升榜', desc: '一周内播放涨幅最高' },
  { id: '17', name: '新歌榜', desc: '最新上架新歌' },
  { id: '62', name: '华语榜', desc: '华语流行金曲' },
  { id: '63', name: '网络榜', desc: '网络热传歌曲' },
  { id: '64', name: '影视榜', desc: '影视原声主题曲' },
];

function normKuwoBangSong(it, fallbackCover) {
  const rid = String(it.id || '').replace(/^MUSIC_/, '');
  if (!rid) return null;
  return {
    id: rid,
    source: 'kuwo',
    name: (it.name || '').replace(/&nbsp;/g, ' ').trim(),
    artists: [{ id: String(it.artistid || ''), name: (it.artist || '').replace(/&nbsp;/g, ' ').trim() }],
    album: { id: String(it.albumid || ''), name: (it.album || '').replace(/&nbsp;/g, ' ').trim() },
    cover: imgProxy(it.web_albumpic_short ? (KW_COVER + String(it.web_albumpic_short).replace(/^\//, '')) : (it.v9_pic2 || fallbackCover || '')),
    coverFallback: !it.web_albumpic_short && !it.v9_pic2,
    duration: Number(it.song_duration || it.duration || 0) * 1000,
    fee: 0,
  };
}

async function kuwoBang(id, limit = 100) {
  const key = `kw:bang:${id}:${limit}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const url = 'http://kbangserver.kuwo.cn/ksong.s?from=pc&fmt=json&pn=0&rn=' + limit +
    '&type=bang&data=content&id=' + id + '&show_copyright_off=1&pcmp4=1&isbang=1';
  const r = await httpGet(url, KW_HEADERS, 10000);
  let data;
  try { data = JSON.parse(r.text); } catch { throw new ApiError(502, '酷我榜单返回异常'); }
  const meta = KW_BANGS.find(b => b.id === id) || { name: data.name || '排行榜', desc: '' };
  const bangCover = imgProxy(data.v9_pic2 || data.pic2 || '');
  const result = {
    id: 'kw-' + id,
    source: 'kuwo',
    type: 'bang',
    name: data.name || meta.name,
    cover: bangCover,
    description: data.info || meta.desc,
    updateFrequency: data.pub ? (data.pub + ' 更新') : '',
    playCount: 0,
    trackCount: Number(data.num || (data.musiclist || []).length),
    tracks: (data.musiclist || []).map(x => normKuwoBangSong(x, bangCover)).filter(Boolean),
  };
  cacheSet(key, result, TTL.playlist);
  return result;
}

const KW_MOBILE_UA = 'Mozilla/5.0 (iPhone; CPU iPhone OS 16_6 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148';

/* 酷我网页版 anti.s 只给 11 秒试听；完整曲走移动端 convert_url2 的加密接口。
   先用公开解析拿到 mobi 加密地址，再用手机 UA 换出完整 mp3 地址。 */
async function kuwoFullUrl(rid) {
  const key = `kw:full:${rid}`;
  const hit = cacheGet(key);
  if (hit) return hit;

  for (const yz of ['2', '3']) {
    try {
      const proxy = await httpGet(
        'https://api.fanxing.life/api/kw.php?rid=' + encodeURIComponent(rid) + '&yz=' + yz,
        { 'User-Agent': KW_MOBILE_UA, 'Referer': 'https://api.fanxing.life/' },
        12000
      );
      const pd = JSON.parse(proxy.text);
      if (!pd || !pd.url) continue;
      const mobi = await httpGet(pd.url, { 'User-Agent': KW_MOBILE_UA, 'Referer': 'http://mobi.kuwo.cn/' }, 12000);
      const md = JSON.parse(mobi.text);
      const data = (md && md.data) || {};
      if (!data.url) continue;
      const duration = Number(data.duration || 0);
      if (duration > 0 && duration < 30) continue;
      const result = {
        ok: true,
        url: httpsUrl(data.url),
        via: 'kuwo',
        br: Number(data.bitrate || 128) * 1000,
        duration: duration || null,
        full: true,
        preview: false,
        rid,
      };
      cacheSet(key, result, TTL.kwUrl);
      return result;
    } catch { /* 换下一个音质，最后回落到试听 */ }
  }
  return null;
}

async function kuwoPlayUrl(rid) {
  const key = `kw:url:${rid}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const url = 'https://antiserver.kuwo.cn/anti.s?type=convert_url&format=mp3&response=url&rid=MUSIC_' + rid;
  const r = await httpGet(url, KW_HEADERS, 10000);
  const text = (r.text || '').trim();
  if (!/^https?:\/\//.test(text)) throw new ApiError(404, '酷我未取到播放地址');
  const result = { ok: true, url: httpsUrl(text), via: 'kuwo', br: 128000, preview: true };
  cacheSet(key, result, TTL.kwUrl);
  return result;
}

async function kuwoLyric(rid) {
  // 注意：https 版本会返回 status:301「音乐查询失败」，http 正常；
  // 而且该接口偶尔会返回 data:null（前两次失败、第三次成功），需要重试
  const url = 'http://m.kuwo.cn/newh5/singles/songinfoandlrc?musicId=' + rid;
  for (let attempt = 0; attempt < 3; attempt++) {
    try {
      const r = await httpGet(url, { 'Referer': 'https://m.kuwo.cn/' }, 10000);
      const data = JSON.parse(r.text);
      const list = (data.data && data.data.lrclist) || [];
      if (list.length) {
        const lrc = list.map(x => {
          const t = Number(x.time || 0);
          const mm = String(Math.floor(t / 60)).padStart(2, '0');
          const ss = String(Math.floor(t % 60)).padStart(2, '0');
          return `[${mm}:${ss}.${String(Math.floor((t % 1) * 100)).padStart(2, '0')}]${x.lineLyric || ''}`;
        }).join('\n');
        return { lrc, tlyric: '' };
      }
    } catch { /* retry */ }
    if (attempt < 2) await new Promise(r => setTimeout(r, 350));
  }
  return { lrc: '', tlyric: '' };
}

/* 网易云没版权的歌：用歌名 + 歌手去酷我换直链。
   expectedDur（秒）来自歌曲元数据，用来挑「时长对得上」的候选——
   酷我搜索里常混进伴奏、43 秒试听版、翻唱，只按名字取第一条会拿到错版本。 */
async function kuwoFallbackUrl(name, artist, expectedDur) {
  const q = [name, artist].filter(Boolean).join(' ');
  if (!q.trim()) return null;
  const target = Number(expectedDur || 0);
  const key = `kw:fallback:${q}:${Math.round(target)}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  let songs = [];
  try {
    songs = (await kuwoSearch(q, 10, 0)).songs;
  } catch { return null; }
  if (!songs.length) return null;

  // 归一化要吃掉方括号/书名号/冒号这类标题装饰，否则「甲乙丙丁 [你我怎么两清]」永远匹配不上
  const norm = s => (s || '').toLowerCase()
    .replace(/[\[\]【】「」『』《》<>{}:：;；!！?？'"“”‘’·・,，.。()（）\-—_/、|&+~～]/g, '')
    .replace(/\s+/g, '');
  const nameN = norm(name);
  const artistN = norm(String(artist || '').split(/[&,，/、]/)[0]);

  const scored = songs.map((s) => {
    const sn = norm(s.name);
    let score = 0;
    if (sn === nameN) score += 60;
    else if (sn.startsWith(nameN)) score += 45;
    else if (sn.includes(nameN)) score += 30;
    else score -= 40;
    if (artistN) {
      const sa = norm(s.artists?.[0]?.name || '');
      if (sa === artistN) score += 25;
      else if (sa.includes(artistN) || artistN.includes(sa)) score += 15;
      else score -= 10;
    }
    const d = Number(s.duration || 0) / 1000;
    if (target > 0 && d > 0) {
      const diff = Math.abs(d - target);
      if (diff <= 8) score += 40;
      else if (diff <= 20) score += 20;
      else if (diff <= 45) score += 5;
      else score -= 25;
    }
    if (/伴奏|纯音乐|karaoke|instrumental/i.test(s.name)) score -= 45;
    if (/cover|翻唱/i.test(s.name)) score -= 12;
    return { s, score, d };
  }).filter(x => x.score > 0).sort((a, b) => b.score - a.score);

  for (const cand of scored.slice(0, 3)) {
    try {
      const full = await kuwoFullUrl(cand.s.id);
      if (!full) continue;
      const fd = Number(full.duration || 0);
      // 兜底曲的时长必须和元数据对得上，否则宁可返回试听片段也不放错版本
      if (target > 0 && fd > 0 && Math.abs(fd - target) > Math.max(25, target * 0.2)) continue;
      const result = {
        ...full,
        rid: cand.s.id,
        matched: { name: cand.s.name, artist: cand.s.artists?.[0]?.name || '', duration: fd || null },
      };
      cacheSet(key, result, TTL.kwUrl);
      return result;
    } catch { /* 换下一个候选 */ }
  }
  return null;
}

/* ───────────────────────── 业务接口实现 ───────────────────────── */

function officialToplist(p) {
  return ['19723756', '3779629', '2884035', '3778678'].includes(String(p.id));
}

async function homeFromKuwo() {
  const list = [];
  const covers = [];
  for (let i = 0; i < KW_BANGS.length; i++) {
    const b = KW_BANGS[i];
    try {
      const bang = await kuwoBang(b.id, 30);
      list.push({ id: 'kw-' + b.id, source: 'kuwo', type: 'bang', name: b.name, cover: bang.cover || '', playCount: 0, trackCount: bang.trackCount, updateFrequency: bang.updateFrequency, description: b.desc, official: i < 4 });
      covers.push(bang);
    } catch (e) { /* 单榜失败跳过 */ }
  }
  if (!covers.length) throw new ApiError(502, '酷我榜单全部不可用');
  const hot = covers[0];
  return {
    source: 'kuwo',
    hero: { id: hot.id, source: 'kuwo', type: 'bang', name: hot.name, cover: hot.cover || '', playCount: 0, trackCount: hot.trackCount, description: hot.description, kind: 'bang' },
    playlists: list,
    songs: await fillCovers((hot.tracks || []).slice(0, 12)),
    toplist: list,
  };
}


/* 榜单条目没有封面：按 歌名 + 歌手 查一次搜索接口补图（并发 4，失败就留占位） */
async function fillCovers(songs, limit = 12) {
  const targets = songs.slice(0, limit).filter(s => s && s.coverFallback);
  let cursor = 0;
  async function worker() {
    while (cursor < targets.length) {
      const s = targets[cursor++];
      try {
        const kw = (s.name + ' ' + ((s.artists || [])[0] || {}).name).trim();
        const u = 'http://search.kuwo.cn/r.s?from=pc&ft=music&cluster=0&strategy=2012&encoding=utf8&rformat=json' +
          '&ver=kwplayer_ar_9.2.2.1&vipver=1&show_copyright_off=1&newver=1&pagenum=1&pn=0&rn=5&all=' +
          encodeURIComponent(kw) + '&correct=1&isbang=1';
        const r = await httpGet(u, KW_HEADERS, 4000);
        const m = /web_albumpic_short':'([^']+)'/.exec(r.text) || /web_albumpic_short["']?\s*:\s*["']([^"']+)/.exec(r.text);
        if (m && m[1]) {
          s.cover = kwCover(m[1]);
          s.coverFallback = false;
        }
      } catch (e) { /* 静默 */ }
    }
  }
  await Promise.all([worker(), worker(), worker(), worker()]);
  return songs;
}

async function getHome() {
  const key = 'home';
  const hit = cacheGet(key);
  if (hit) return hit;

  // 与电脑版一致：优先网易云（推荐歌单 + 新歌 + 官方榜）
  try {
    const [pers, news, tops] = await Promise.all([
      ne('/api/personalized/playlist?limit=12', TTL.home),
      ne('/api/personalized/newsong?limit=12', TTL.home),
      ne('/api/toplist', TTL.toplist),
    ]);
    const playlists = (pers.result || []).map(p => normNeteasePlaylist(p, false));
    const songs = (news.result || []).map(x => {
      const s = normSong(x.song || x, x.picUrl);
      if (s && !s.cover) s.cover = imgSize(x.picUrl || '', 500);
      return s;
    }).filter(Boolean);
    const toplist = (tops.list || []).filter(officialToplist).map(t => ({
      id: String(t.id), source: 'netease', type: 'playlist',
      name: cleanName(t.name), cover: imgSize(t.coverImgUrl, 500), playCount: 0,
      trackCount: Number(t.trackCount || 0), updateFrequency: t.updateFrequency || '',
    }));
    const data = {
      source: 'netease',
      hero: playlists[0] ? { ...playlists[0], kind: 'playlist' } : null,
      playlists, songs, toplist,
    };
    cacheSet(key, data, TTL.home);
    return data;
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    const kw = await homeFromKuwo();
    kw.degraded = true;
    if (kw.hero) kw.hero.trackCount = kw.hero.trackCount || 0;
    cacheSet(key, kw, 3 * 60 * 1000);
    return kw;
  }
}

async function getToplist() {
  const key = 'toplist';
  const hit = cacheGet(key);
  if (hit) return hit;
  try {
    const d = await ne('/api/toplist', TTL.toplist);
    const list = (d.list || []).map(t => ({
      id: String(t.id), source: 'netease', type: 'playlist',
      name: cleanName(t.name), cover: imgSize(t.coverImgUrl, 500), playCount: Number(t.playCount || 0),
      trackCount: Number(t.trackCount || 0), updateFrequency: t.updateFrequency || '',
      description: t.description || '', official: officialToplist(t),
    }));
    const res = { source: 'netease', list };
    cacheSet(key, res, TTL.toplist);
    return res;
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    const list = [];
    const seenCover = {};
    for (let i = 0; i < KW_BANGS.length; i++) {
      const b = KW_BANGS[i];
      let cover = '', trackCount = 0, freq = '';
      try {
        const bang = await kuwoBang(b.id, 30);
        cover = bang.cover || '';
        if (cover && seenCover[cover]) cover = '';
        else if (cover) seenCover[cover] = 1;
        trackCount = bang.trackCount || 0;
        freq = bang.updateFrequency || '';
      } catch (err) { /* 单榜失败仍保留入口 */ }
      list.push({
        id: 'kw-' + b.id, source: 'kuwo', type: 'bang', name: b.name,
        cover, playCount: 0, trackCount, updateFrequency: freq,
        description: b.desc, official: i < 4
      });
    }
    const res = { source: 'kuwo', degraded: true, list };
    cacheSet(key, res, 5 * 60 * 1000);
    return res;
  }
}

async function getPlaylist(id) {
  if (/^kw-/.test(id)) {
    const bangId = id.slice(3);
    const bang = await kuwoBang(bangId, 200);
    // 榜单条目本身不带单曲封面，前 24 首按歌名+歌手补真图
    if (bang && Array.isArray(bang.tracks)) bang.tracks = await fillCovers(bang.tracks, 24);
    return { playlist: bang, degraded: true };
  }
  const key = `playlist:${id}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const d = await ne('/api/playlist/detail?id=' + encodeURIComponent(id), TTL.playlist);
  if (!d.result) throw new ApiError(404, '歌单不存在');
  const playlist = normNeteasePlaylist(d.result, true);
  if (d.result.updateFrequency) { playlist.updateFrequency = d.result.updateFrequency; playlist.type = 'bang'; }
  if (!playlist.tracks || !playlist.tracks.length) {
    playlist.tracks = (d.result.tracks || []).map(x => normSong(x)).filter(Boolean);
  }
  try {
    const tl = await getToplist();
    const t = (tl.list || []).find(x => String(x.id) === String(id));
    if (t) {
      playlist.type = 'bang';
      if (!playlist.updateFrequency) playlist.updateFrequency = t.updateFrequency || '';
    }
  } catch (e) { /* 榜单标记失败不影响播放 */ }
  const res = { playlist, source: 'netease' };
  cacheSet(key, res, TTL.playlist);
  return res;
}

async function getSearch(kw, type, limit, offset) {
  const key = `search:${type}:${kw}:${limit}:${offset}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const neType = { song: 1, playlist: 1000, artist: 100 }[type] || 1;

  if (type === 'song') {
    // 纯酷我优先：网易云搜索接口不带封面，混排会出现大量无图条目
    try {
      const only = await kuwoSearch(kw, limit, offset);
      if (only && only.songs && only.songs.length) {
        const songs = await fillCovers(only.songs, Math.min(limit, 12));
        const res = { type, source: 'kuwo', degraded: false, total: Number(only.total || songs.length), songs };
        cacheSet(key, res, TTL.search);
        return res;
      }
    } catch (e) { /* 回落混合源 */ }
    const [nePart, kwPart] = await Promise.allSettled([
      ne('/api/search/get/web?s=' + encodeURIComponent(kw) + '&type=1&limit=' + limit + '&offset=' + offset, TTL.search),
      kuwoSearch(kw, limit, offset),
    ]);
    const neSongs = nePart.status === 'fulfilled'
      ? ((nePart.value.result || {}).songs || []).map(x => normSong(x)).filter(Boolean) : [];
    const kwSongs = kwPart.status === 'fulfilled' ? kwPart.value.songs : [];
    if (!neSongs.length && !kwSongs.length) {
      if (nePart.status === 'rejected' && nePart.reason instanceof ApiError) throw nePart.reason;
      if (kwPart.status === 'rejected' && kwPart.reason instanceof ApiError) throw kwPart.reason;
    }
    const seen = new Set();
    const norm = s => (s || '').toLowerCase().replace(/[\s·・,，()（）\-—_/、|]/g, '');
    const merged = [];
    for (const s of neSongs) {
      const k = norm(s.name) + '|' + norm(s.artists[0]?.name);
      if (seen.has(k)) continue;
      seen.add(k); merged.push(s);
    }
    for (const s of kwSongs) {
      const k = norm(s.name) + '|' + norm(s.artists[0]?.name);
      if (seen.has(k)) continue;
      seen.add(k); merged.push(s);
    }
    const neTotal = nePart.status === 'fulfilled' ? Number((nePart.value.result || {}).songCount || 0) : 0;
    const kwTotal = kwPart.status === 'fulfilled' ? Number(kwPart.value.total || 0) : 0;
    const res = {
      type, source: neSongs.length ? 'netease' : 'kuwo',
      degraded: !neSongs.length && kwSongs.length > 0,
      total: Math.max(neTotal, kwTotal, merged.length),
      songs: merged,
    };
    cacheSet(key, res, TTL.search);
    return res;
  }

  try {
    const d = await ne('/api/search/get/web?s=' + encodeURIComponent(kw) +
      '&type=' + neType + '&limit=' + limit + '&offset=' + offset, TTL.search);
    const r = d.result || {};
    let res;
    if (type === 'playlist') {
      res = {
        type, source: 'netease', total: Number(r.playlistCount || 0),
        playlists: (r.playlists || []).map(p => ({
          id: String(p.id), source: 'netease', type: 'playlist', name: p.name || '',
          cover: imgSize(p.coverImgUrl || '', 500), playCount: Number(p.playCount || 0),
          trackCount: Number(p.trackCount || 0), creator: p.creator ? { nickname: p.creator.nickname } : null,
        })),
      };
    } else {
      res = {
        type, source: 'netease', total: Number(r.artistCount || 0),
        artists: (r.artists || []).map(a => ({
          id: String(a.id), source: 'netease', name: a.name || '',
          cover: imgSize(a.picUrl || a.img1v1Url || '', 500),
          alias: a.alias || [], albumSize: Number(a.albumSize || 0), musicSize: Number(a.musicSize || 0),
        })),
      };
    }
    cacheSet(key, res, TTL.search);
    return res;
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    if (type !== 'song') {
      const res = {
        type, source: 'kuwo', degraded: true, total: 0,
        playlists: [], artists: [],
        notice: '网易云接口暂时受限，歌单/歌手搜索稍后再试，先听单曲吧',
      };
      cacheSet(key, res, 60 * 1000);
      return res;
    }
    const kwRes = await kuwoSearch(kw, limit, offset);
    const res = { type: 'song', source: 'kuwo', degraded: true, total: kwRes.total, songs: kwRes.songs };
    cacheSet(key, res, 5 * 60 * 1000);
    return res;
  }
}

async function getArtist(id) {
  const key = `artist:${id}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const d = await ne('/api/v1/artist/' + encodeURIComponent(id), TTL.artist);
  if (!d.artist) throw new ApiError(404, '歌手不存在');
  const res = {
    source: 'netease',
    artist: {
      id: String(d.artist.id), name: d.artist.name || '', cover: imgSize(d.artist.picUrl || d.artist.img1v1Url || '', 500),
      alias: d.artist.alias || [], briefDesc: (d.artist.briefDesc || '').slice(0, 500),
      musicSize: Number(d.artist.musicSize || 0), albumSize: Number(d.artist.albumSize || 0),
    },
    songs: (d.hotSongs || []).slice(0, 50).map(x => normSong(x)).filter(Boolean),
  };
  cacheSet(key, res, TTL.artist);
  return res;
}

function estimateDuration(size, br) {
  const s = Number(size || 0), b = Number(br || 0);
  return s > 0 && b > 0 ? s / (b / 8) : 0;
}

/* 判定「这段直链是不是试听片段」。
   只看 size/br 算出的时长 <45s 是不够的：网易云的试听恰好常常给 45.0~45.9 秒，
   严格小于 45 会漏判，于是 45 秒试听被当成完整曲播出去（这就是「只有四十五秒」）。
   权威判据是接口自己的 freeTrialInfo.end（试听结束秒数），时长比对只作兜底。 */
function trialSeconds(item, duration) {
  const fti = item && item.freeTrialInfo;
  if (fti && Number(fti.end) > 0) return Number(fti.end);
  return 0;
}
function isTrialClip(item, duration, expectedDur) {
  if (trialSeconds(item, duration) > 0) return true;
  if (!duration || duration <= 0) return false;
  // 没有 freeTrialInfo 时按「明显短于元数据」判：留足余量，避免把现场版/剪辑版误判成试听
  if (expectedDur > 0) {
    const short = duration < expectedDur - Math.max(20, expectedDur * 0.35);
    return short && duration < 150;
  }
  return duration < 60;
}

async function getSongUrl({ source, id, name, artist, expectedDur }) {
  // 统一走酷我：先按歌名+歌手在酷我找完整曲，找不到再回落原来的链路
  if (source !== 'kuwo') {
    const kkey = `kwfirst:${name}:${artist}:${Math.round(Number(expectedDur) || 0)}`;
    const khit = cacheGet(kkey);
    if (khit && khit.ok) return khit;
    try {
      const kw = await kuwoFallbackUrl(name || '', artist || '', expectedDur);
      if (kw && kw.ok) {
        const res = { ...kw, fallback: true, via: 'kuwo', preferKuwo: true };
        cacheSet(kkey, res, TTL.kwUrl);
        return res;
      }
    } catch (e) { /* 继续回落 */ }
  }
  if (source === 'kuwo') {
    const full = await kuwoFullUrl(id);
    if (full) return full;
    return kuwoPlayUrl(id);
  }

  const key = `url:${id}:${Math.round(Number(expectedDur) || 0)}`;
  const hit = cacheGet(key);
  if (hit && hit.ok) return hit;

  try {
    const d = await ne('/api/song/enhance/player/url?ids=%5B' + encodeURIComponent(id) + '%5D&br=320000', TTL.url);
    const item = (d.data || [])[0] || {};
    if (item.url) {
      const br = Number(item.br || 0);
      const size = Number(item.size || 0);
      const duration = estimateDuration(size, br);
      const trial = isTrialClip(item, duration, Number(expectedDur) || 0);
      // 试听片段：优先去酷我换完整曲（时长要能对上，避免换成伴奏/翻唱）
      if (trial) {
        const fb = await kuwoFallbackUrl(name || '', artist || '', expectedDur);
        if (fb && fb.full) {
          const res = {
            ...fb, fallback: true, neFee: item.fee, neCode: item.code,
            neDuration: duration ? Math.round(duration) : null,
            neTrial: trialSeconds(item, duration) || (duration ? Math.round(duration) : null),
          };
          cacheSet(key, res, TTL.kwUrl);
          return res;
        }
      }
      const res = {
        ok: true, url: httpsUrl(item.url), br, size, fee: item.fee, via: 'netease',
        duration: duration || null, full: !trial, preview: trial,
        trialSeconds: trial ? (trialSeconds(item, duration) || (duration ? Math.round(duration) : null)) : null,
      };
      cacheSet(key, res, trial ? TTL.kwUrl : TTL.url);
      return res;
    }
    // 没直链：VIP / 版权限制，走酷我换完整曲
    const fb = await kuwoFallbackUrl(name || '', artist || '', expectedDur);
    if (fb) {
      const res = { ...fb, fallback: true, neFee: item.fee, neCode: item.code };
      cacheSet(key, res, TTL.kwUrl);
      return res;
    }
    return { ok: false, reason: item.fee === 1 || item.fee === 4 ? 'vip' : 'copyright', fee: item.fee, code: item.code };
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
    const fb = await kuwoFallbackUrl(name || '', artist || '', expectedDur);
    if (fb) return { ...fb, fallback: true, neError: e.message };
    return { ok: false, reason: 'upstream', message: e.message };
  }
}

async function getLyric(source, id, name, artist) {
  if (source === 'kuwo') return kuwoLyric(id);
  let lrc = '', tlyric = '';
  try {
    const d = await ne('/api/song/lyric?id=' + encodeURIComponent(id) + '&lv=1&tv=1', TTL.lyric);
    lrc = (d.lrc && d.lrc.lyric) || '';
    tlyric = (d.tlyric && d.tlyric.lyric) || '';
  } catch (e) {
    if (!(e instanceof ApiError)) throw e;
  }
  if (!lrc.trim() && name) {
    // 网易云没歌词时，用歌名去酷我找一份
    try {
      const q = [name, artist].filter(Boolean).join(' ');
      const songs = (await kuwoSearch(q, 3, 0)).songs;
      const hit = songs.find(x => (x.name || '').includes(name)) || songs[0];
      if (hit) return await kuwoLyric(hit.id);
    } catch { /* ignore */ }
  }
  return { lrc, tlyric };
}

async function getComments(id, limit, offset) {
  const key = `comments:${id}:${limit}:${offset}`;
  const hit = cacheGet(key);
  if (hit) return hit;
  const d = await ne('/api/v1/resource/comments/R_SO_4_' + encodeURIComponent(id) + '?limit=' + limit + '&offset=' + offset, TTL.comments);
  const map = c => ({
    id: String(c.commentId || c.id || ''),
    content: c.content || '',
    liked: Number(c.likedCount || 0),
    time: Number(c.time || 0),
    user: { nickname: (c.user && c.user.nickname) || '网易云用户', avatar: httpsUrl((c.user && c.user.avatarUrl) || '') },
  });
  const res = {
    total: Number(d.total || 0),
    hot: (d.hotComments || []).map(map),
    list: (d.comments || []).map(map),
  };
  cacheSet(key, res, TTL.comments);
  return res;
}


/* ───────── 手机端桥接：原生 HTTP → Promise ───────── */
(function () {
  const pending = new Map();
  let seq = 0;
  window.__dfzHttpDone = function (id, payload) {
    const cb = pending.get(String(id));
    if (!cb) return;
    pending.delete(String(id));
    let p;
    try { p = JSON.parse(payload); } catch (e) { p = { status: 0, text: '' }; }
    cb({
      status: p.status | 0,
      ok: (p.status | 0) >= 200 && (p.status | 0) < 300,
      headers: { get: function (k) { return String(k).toLowerCase() === 'content-type' ? (p.type || '') : null; } },
      text: async function () { return p.text || ''; },
      json: async function () { return JSON.parse(p.text || '{}'); },
      arrayBuffer: async function () { return new Uint8Array(0).buffer; }
    });
  };
  window.nf = function (url, opts) {
    opts = opts || {};
    return new Promise(function (resolve, reject) {
      const id = String(++seq);
      pending.set(id, resolve);
      try { window.DFZ.http(id, String(url), JSON.stringify(opts.headers || {})); }
      catch (e) { console.log('DFZCALL ' + e + ' ' + (e && e.message)); pending.delete(id); reject(e); }
    });
  };
})();

/* ───────── 供页面调用的接口分发 ───────── */
window.__musicApi = async function (path, qs) {
  const q = new URLSearchParams(qs || '');
  try {
    switch (path) {
      case '/api/health': return { ok: true, service: 'lingting-app', now: Date.now() };
      case '/api/home': return await getHome();
      case '/api/toplist': return await getToplist();
      case '/api/playlist': return await getPlaylist(q.get('id') || '');
      case '/api/search': {
        const kw = (q.get('kw') || '').trim();
        if (!kw) throw new ApiError(400, '缺少搜索关键词');
        return await getSearch(kw, q.get('type') || 'song', Math.min(50, Number(q.get('limit')) || 20), Math.max(0, Number(q.get('offset')) || 0));
      }
      case '/api/artist': return await getArtist(q.get('id') || '');
      case '/api/song/url': return await getSongUrl({
        source: q.get('source') || 'netease', id: q.get('id') || '', name: q.get('name') || '', artist: q.get('artist') || '',
        expectedDur: Number(q.get('dur')) || 0,
      });
      case '/api/lyric': return await getLyric(q.get('source') || 'netease', q.get('id') || '', q.get('name') || '', q.get('artist') || '');
      case '/api/comments': return await getComments(q.get('id') || '', Math.min(50, Number(q.get('limit')) || 20), Number(q.get('offset')) || 0);
      default: throw new ApiError(404, '接口不存在');
    }
  } catch (e) {
    if (e && e.name === 'ApiError') throw e;
    if (e instanceof ApiError) throw e;
    const err = new ApiError(500, (e && e.message) || '服务器内部错误');
    throw err;
  }
};

/* 手机端统一走 fetch → 原生 /api-proxy（比 JS 桥稳，且不受 CORS 限制） */
(function () {
  function b64u(s) {
    return btoa(unescape(encodeURIComponent(String(s)))).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  }
  window.nf = function (url, opts) {
    return fetch('/api-proxy?u=' + b64u(url)).then(function (r) {
      return r.text().then(function (t) {
        return {
          status: r.status,
          ok: r.status >= 200 && r.status < 300,
          headers: { get: function (k) { return r.headers.get(k); } },
          text: function () { return Promise.resolve(t); },
          json: function () { return Promise.resolve(JSON.parse(t)); },
          arrayBuffer: function () { return Promise.resolve(new Uint8Array(0).buffer); }
        };
      });
    });
  };
})();
