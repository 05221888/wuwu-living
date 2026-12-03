/* ============================================================
   五五工作台 · 磁力搜索（magnet.js）v2 —— 十八源
   把 ~/D盘/magnet-search（mx CLI / :7788 Web，17 源版本）的适配器移植进 WebView 壳。

   为什么不能直接 fetch：
     工作台页面是 file:///android_asset/index.html，跨源 fetch 一律被 CORS 拦
     （status 恒 0，和「电脑版 DSH 探测」当年踩的是同一个坑）。
     ⇒ 手机里走原生桥 AndroidStore.httpGet / httpReq；
       桌面预览（node serve.cjs）走 /api/fetch 本地代理；
       两者都不可用时才降级直连 fetch（大概率失败，会如实报错）。

   播放器（v7.26 已做，不是在前端做的）：
     边下边播需要 BT 协议栈 + 本地 Range 服务 + 原生解码器，WebView 里做不了
     （不是"塞 Node 运行时"，是 Chromium 的媒体栈根本不认 MKV/TS）。
     所以它落在**原生层**：libtorrent4j（真 BT 引擎）+ BtStreamServer（127.0.0.1
     的 Range 服务）+ ExoPlayer（MediaCodec 硬解），JS 只负责调 AndroidStore.btPlay。
     本模块职责不变：搜到 → 交给原生播 / 复制 / 打开。

   源清单（2026-10-23 与电脑版 mx 对齐；每个源的解析器都用真实页面夹具单测过）：
     apibay    直连  JSON        英文/资源名索引（中文查询必须靠相关性过滤）
     btbtla    直连  三级链路    中文影视
     zzb       直连  base64      种子吧 → /seed/<id>
     sobt      直连  base64      Sobt  → /doc/<id>.html
     btfox     直连  POST+302    磁力蜘蛛（要原始关键词，不是 base64）
     omagnet   直连  POST+302    ØMagnet（同上）
     clb       需代理 base64url  磁力吧 → /detail/<id>
     dabaicai  直连  RC4+hex     大白菜私有接口（列表页直出 magnet）
     knaben    直连  URL 编码    ★ 元搜索，10 个子分类并发，结果自带分类
     nyaa      需代理 URL 编码   番剧/音乐/文学 三分类
     bt4g      需代理 RSS        BT4G，对中文有效
     animetosho直连  URL 编码    番剧索引（btih 可能是 base32）
     eztv      直连  JSON 美剧（API 不支持关键词 ⇒ 拉最新 100 条本地过滤）
     dmhy      需代理 列表页直出 magnet（含 base32 hash，要转 hex）
     mikan     需代理 RSS → 详情页
     zhongziso 需代理 列表页直出 magnet
     zhaocili  ——    已停用（六镜像 /search 全 500，条目保留 enabled:false）

   v7.20 相对 v7.15 的升级（对齐电脑版 2026-10-23 那一版）：
     ① 源从 8 个补到 16 个（新增上面九个，去掉已死的找磁力）
     ② 相关性从「命中/不命中」升级为三档（完全命中 > 弱相关 > 丢弃），并做繁→简归一化
     ③ 反爬壳解码（页面被塞进 document.write(Base64...) 时先解壳再解析）
     ④ 关键词编码四种（URL / 标准 base64 / base64url / RC4+hex）逐站对齐 —— 传错不报错，只是 0 条
     ⑤ 结果带分类（cat/type），前端可按「影视/音乐/书籍/番剧」筛
     ⑥ 整串搜空时按「最有信息量的词」自动重查一轮（只对快的源，慢的源不重查）
   ============================================================ */
(function () {
'use strict';
if (window.MAG) return;

/* ---------------- 基础工具 ---------------- */
var HTML_ESC = { '&amp;': '&', '&lt;': '<', '&gt;': '>', '&quot;': '"', '&#39;': "'", '&nbsp;': ' ' };
function txt(s) {
  return String(s == null ? '' : s)
    .replace(/<[^>]+>/g, '')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&#39;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/\s+/g, ' ')
    .trim();
}
function unesc(s) {
  return String(s == null ? '' : s).replace(/&(amp|lt|gt|quot|#39|nbsp);/g, function (m) { return HTML_ESC[m] || m; });
}
function enc(s) { return encodeURIComponent(s); }
function b64(s) {
  // 种子吧 / Sobt 的搜索参数是 base64(关键词)，不是 URL 编码。
  // 负向臂实测：换成 encodeURIComponent → HTTP 200 但 0 条（静默空结果，不报错）。
  try { return btoa(unescape(encodeURIComponent(String(s)))); } catch (e) { return ''; }
}
function b64url(s) {
  // 磁力吧 clb13.vip 要 base64url（去 padding、+ → -、/ → _）。
  // 与标准 base64 在中文场景下只差这两个字符，但传错就是 0 条，别图省事。
  return b64(s).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}
/* UTF-8 → 字节数组（RC4 要按字节算，不能按 charCode） */
function utf8Bytes(str) {
  var s = unescape(encodeURIComponent(String(str)));
  var out = [];
  for (var i = 0; i < s.length; i++) out.push(s.charCodeAt(i) & 0xff);
  return out;
}
/* RC4 + 转大写 hex —— 大白菜（dabaicai）私有接口的搜索参数。
   key 来自 APK（木风搜 / com.somagnet 的 Aes.java，名为 Aes 实际是 RC4）。
   ★ 传明文或 base64 都是 HTTP 200 + 0 条，不报错，极难自查。 */
var RC4_KEY = 'IlIlIlIlIIllI1lIlIIllII';
function rc4Hex(str) {
  var key = [];
  var k0 = utf8Bytes(RC4_KEY);
  for (var a = 0; a < k0.length; a++) key.push(k0[a]);
  var data = utf8Bytes(str);
  var S = [];
  var i, j = 0, t;
  for (i = 0; i < 256; i++) S[i] = i;
  for (i = 0; i < 256; i++) {
    j = (j + S[i] + key[i % key.length]) & 255;
    t = S[i]; S[i] = S[j]; S[j] = t;
  }
  var i2 = 0, j2 = 0, out = '';
  for (var n = 0; n < data.length; n++) {
    i2 = (i2 + 1) & 255;
    j2 = (j2 + S[i2]) & 255;
    t = S[i2]; S[i2] = S[j2]; S[j2] = t;
    var b = data[n] ^ S[(S[i2] + S[j2]) & 255];
    out += ('0' + b.toString(16)).slice(-2);
  }
  return out.toUpperCase();
}

/* ---------------- 磁力链 ---------------- */
// ★ tracker 池：2026-10-22 在 macOS 上逐个实测，本机 UDP 出口被阻断，故只用 HTTP 系。
//   旧版 5 条全 udp:// 且 4 条不可达 —— 那是「点了半天加载不出来」的直接原因。
var MAGNET_TRACKERS = [
  'http://tracker.opentrackr.org:1337/announce',
  'http://tracker.dler.org:6969/announce',
  'http://tracker2.dler.org:80/announce',
  'http://tracker.qu.ax:6969/announce',
  'http://tracker.renfei.net:8080/announce'
];
// 检测死活时问的池子（比磁力链里挂的多两条补漏）
var PROBE_TRACKERS = MAGNET_TRACKERS.concat([
  'http://tracker.mywaifu.best:6969/announce',
  'http://ipv4announce.sktorrent.eu:6969/announce'
]);

function base32ToHex(b32) {
  var A = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
  var bits = '';
  var s = String(b32).toUpperCase();
  for (var i = 0; i < s.length; i++) {
    var v = A.indexOf(s.charAt(i));
    if (v < 0) return null;
    bits += ('00000' + v.toString(2)).slice(-5);
  }
  var hex = '';
  for (var j = 0; j + 4 <= bits.length && hex.length < 40; j += 4) {
    hex += parseInt(bits.slice(j, j + 4), 2).toString(16);
  }
  return hex.length === 40 ? hex.toLowerCase() : null;
}
function normalizeHash(h) {
  if (!h) return null;
  var s = String(h).trim();
  if (/^[a-fA-F0-9]{40}$/.test(s)) return s.toLowerCase();
  if (/^[A-Z2-7]{32}$/.test(s)) return base32ToHex(s);
  return null;
}
function hashFromMagnet(m) {
  var mm = String(m).match(/xt=urn:btih:([A-Za-z0-9]+)/);
  return mm ? normalizeHash(mm[1]) : null;
}
function buildMagnet(infoHash, name) {
  var h = normalizeHash(infoHash);
  if (!h) return null;
  var tr = '';
  for (var i = 0; i < MAGNET_TRACKERS.length; i++) tr += '&tr=' + enc(MAGNET_TRACKERS[i]);
  var dn = name ? '&dn=' + enc(name) : '';
  return 'magnet:?xt=urn:btih:' + h.toUpperCase() + dn + tr;
}
/* 站点给的磁力常带 80+ tracker（dmhy 单条 2000+ 字符）⇒ 只取 infoHash 用内置
   精简 tracker 重建，长度压到 < 700，手机上复制/粘贴才不会卡。 */
function cleanMagnet(raw, name) {
  var h = hashFromMagnet(raw);
  return h ? (buildMagnet(h, name) || raw) : String(raw || '').replace(/[&\s]+$/, '');
}
function clean(m, name) {
  var raw = String(m == null ? '' : m).replace(/&amp;/g, '&').replace(/&#43;/g, '+').trim();
  var h = hashFromMagnet(raw);
  if (h) return buildMagnet(h, name) || raw;
  return raw.replace(/[&\s]+$/, '');
}

/* ---------------- HTML 实体 ---------------- */
/* 标题/体积字段里 &#039; &amp; 大量出现，不解会把 Schaum&#039;s 原样显示给用户 */
function decodeEnt(s) {
  if (!s) return '';
  return String(s)
    .replace(/&#x([0-9a-f]+);/gi, function (m, h) { return String.fromCharCode(parseInt(h, 16)); })
    .replace(/&#(\d+);/g, function (m, d) { return String.fromCharCode(parseInt(d, 10)); })
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .replace(/&quot;/g, '"')
    .replace(/&apos;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>');
}

/* ============================================================
   关键词相关性（三档分级）
   ★ 旧版是「整串必须连续出现」+「多词必须全命中」，于是：
       搜「进击的巨人最终季」→ 标题「进击的巨人 完结篇」被直接丢掉
       搜「流浪地球 4K」    → 标题「流浪地球 1080p」被直接丢掉
     用户感受就是「明明有，但搜不到」。
   ★ 新版三档：tier 2 完全命中 / tier 1 弱相关（照样给出，排后面）/ tier 0 无关（丢弃）
   ★ 汉字必须「连续命中」才算覆盖 —— 逐字散落会让「三体」匹配到「艹三回…肉体」，
     BT4G 搜「三体」把色情标题全放进来就是这么来的（已复现）。
   ============================================================ */
var HANT_TO_HANS = {"進擊的巨人":"进击的巨人","最終季":"最终季","劇場版":"剧场版","無限城":"无限城","鬼滅之刃":"鬼灭之刃","無限列車":"无限列车","中文字幕":"中文字幕","內嵌":"内嵌","雙語":"双语","粵語":"粤语","日語":"日语","國語":"国语","完結":"完结","全集":"全集","合集":"合集","高清":"高清","藍光":"蓝光","超清":"超清","畫質":"画质","修復":"修复","重製":"重制","未刪減":"未删减","完整版":"完整版","特別篇":"特别篇","番外篇":"番外篇","進擊":"进击","最終":"最终","第一章":"第一章","第二章":"第二章","第三章":"第三章","擊":"击","終":"终","劇":"剧","場":"场","滅":"灭","靈":"灵","戰":"战","記":"记","龍":"龙","貓":"猫","這":"这","說":"说","對":"对","時":"时","間":"间","開":"开","關":"关","還":"还","會":"会","來":"来","後":"后","現":"现","實":"实","點":"点","麼":"么","樣":"样","過":"过","種":"种","動":"动","頭":"头","體":"体","發":"发","經":"经","給":"给","讓":"让","見":"见","覺":"觉","變":"变","邊":"边","愛":"爱","聽":"听","寫":"写","讀":"读","語":"语","話":"话","電":"电","視":"视","聲":"声","書":"书","車":"车","門":"门","風":"风","飛":"飞","馬":"马","鳥":"鸟","魚":"鱼","鳳":"凤","齊":"齐","齒":"齿","龜":"龟","國":"国","學":"学","華":"华","灣":"湾","歡":"欢","樂":"乐","節":"节","慶":"庆","夢":"梦","鄉":"乡","縣":"县","鎮":"镇","區":"区","號":"号","樓":"楼","層":"层","級":"级","組":"组","織":"织","隊":"队","員":"员","師":"师","導":"导","領":"领","總":"总","統":"统","軍":"军","鬥":"斗","爭":"争","勝":"胜","敗":"败","殺":"杀","傷":"伤","殘":"残","劍":"剑","槍":"枪","彈":"弹","藥":"药","醫":"医","護":"护","術":"术","藝":"艺","創":"创","製":"制","廠":"厂","業":"业","產":"产","貨":"货","價":"价","錢":"钱","費":"费","買":"买","賣":"卖","購":"购","賬":"账","單":"单","據":"据","報":"报","紙":"纸","網":"网","頁":"页","線":"线","絡":"络","連":"连","續":"续","斷":"断","歸":"归","檔":"档","資":"资","庫":"库","備":"备","復":"复","刪":"删","選":"选","擇":"择","項":"项","確":"确","認":"认","設":"设","圖":"图","標":"标","碼":"码","鍵":"键","盤":"盘","顯":"显","軟":"软","瀏":"浏","覽":"览","載":"载","舊":"旧","內":"内","東":"东","寶":"宝","貝":"贝","藏":"藏","戲":"戏","專":"专","輯":"辑","漫":"漫","冊":"册","兒":"儿","們":"们","個":"个","為":"为","與":"与","於":"于","並":"并","親":"亲","爾":"尔","葉":"叶","蘭":"兰","羅":"罗","麗":"丽","亞":"亚","維":"维","納":"纳","絲":"丝","凱":"凯","薩":"萨","傑":"杰","魯":"鲁","諾":"诺","達":"达","遜":"逊","馮":"冯","蕭":"萧","蔣":"蒋","鄧":"邓","劉":"刘","陳":"陈","楊":"杨","趙":"赵","黃":"黄","張":"张","吳":"吴","鄭":"郑","孫":"孙","許":"许","謝":"谢","韓":"韩","盧":"卢","蘇":"苏","賈":"贾","鍾":"钟","譚":"谭","廖":"廖","鄒":"邹","陸":"陆","顧":"顾","龔":"龚","龐":"庞","賴":"赖","賀":"贺","喬":"乔","湯":"汤","萬":"万","獸":"兽","獵":"猎","騎":"骑","獄":"狱","戀":"恋","慘":"惨","擔":"担","負":"负","財":"财","貧":"贫","責":"责","貴":"贵","貸":"贷","貼":"贴","賓":"宾","賞":"赏","賠":"赔","賢":"贤","質":"质","賺":"赚","賽":"赛","贊":"赞","趕":"赶","趨":"趋","躍":"跃","軌":"轨","軸":"轴","較":"较","輔":"辅","輕":"轻","輛":"辆","輝":"辉","輸":"输","轉":"转","轟":"轰","辯":"辩","農":"农","迅":"迅","迴":"回","遊":"游","運":"运","遠":"远","適":"适","遲":"迟","遷":"迁","遺":"遗","遼":"辽","邁":"迈","鄰":"邻","醬":"酱","釋":"释","針":"针","銀":"银","銅":"铜","鋼":"钢","錄":"录","鍋":"锅","鏡":"镜","鐘":"钟","鐵":"铁","鑄":"铸","鑑":"鉴","閉":"闭","閒":"闲","閱":"阅","闆":"板","陣":"阵","陰":"阴","陽":"阳","階":"阶","隨":"随","險":"险","隱":"隐","雖":"虽","雙":"双","雜":"杂","雞":"鸡","離":"离","難":"难","雲":"云","需":"需","靜":"静","響":"响","頂":"顶","順":"顺","須":"须","頓":"顿","頻":"频","顆":"颗","題":"题","類":"类","飯":"饭","飲":"饮","飽":"饱","養":"养","餘":"余","館":"馆","駕":"驾","驗":"验","髮":"发","鮮":"鲜","麥":"麦","麵":"面","黨":"党","齡":"龄"};
// 整词先替、再逐字替（顺序不能反，否则「進擊」会被先拆成两个字）
var HANT_MULTI = (function () {
  var all = [];
  for (var k in HANT_TO_HANS) if (Object.prototype.hasOwnProperty.call(HANT_TO_HANS, k) && k.length > 1) all.push(k);
  all.sort(function (a, b) { return b.length - a.length; });
  return all;
})();
var CJK_RE = /[\u3400-\u9fff\uf900-\ufaff\u3040-\u30ff]/;
function toHans(s) {
  if (!CJK_RE.test(s)) return s;
  var out = String(s);
  for (var i = 0; i < HANT_MULTI.length; i++) {
    var k = HANT_MULTI[i];
    if (out.indexOf(k) >= 0) out = out.split(k).join(HANT_TO_HANS[k]);
  }
  var r = '';
  for (var j = 0; j < out.length; j++) r += (HANT_TO_HANS[out.charAt(j)] || out.charAt(j));
  return r;
}
// 可选词：年份 + 常见分辨率/编码/封装/来源标签（不参与分母）
var OPTIONAL_RE = /^(?:\d{4}s?|\d{3,4}p|2160p|1440p|1080p|720p|480p|4k|8k|hd|sd|fhd|uhd|bluray|blu-?ray|web-?dl|webrip|web|br|dvd(rip)?|hd-?tv|hdtv|x26[456]|h\.?26[456]|hevc|av1|xvid|divx|h264|10 ?bit|8 ?bit|hdr(10(\+)?| dolby ?vision| dv)?|sdr|ddp? ?5\.?1|atmos|dts( -?hd)?|aac\d?\.?0?|ac3|mp4|mkv|avi|mov|wmv|ts|m2ts|flv|iso|torrent|种子|合集|全集|完整?版?|未删减|修复版?|重制|国英?多?音轨?|中英?字幕?|简繁?英?字幕?|内?嵌?字幕|无字|双语)$/;
function normText(s) {
  return toHans(String(s == null ? '' : s)).toLowerCase()
    .replace(/[.\-_+/,、|~！!？?（）()【】\[\]:：'"’”‘“]/g, ' ')
    .replace(/\s+/g, ' ')
    .trim();
}
function cjkChars(word) {
  var out = [];
  var seen = {};
  for (var i = 0; i < word.length; i++) {
    var ch = word.charAt(i);
    if (CJK_RE.test(ch) && !seen[ch]) { seen[ch] = 1; out.push(ch); }
  }
  return out;
}
function isOptional(w) { return OPTIONAL_RE.test(w); }
/* 最长公共连续子串长度（汉字必须连着出现才算命中） */
function longestCommonRun(hay, needle) {
  if (!hay || !needle) return 0;
  var best = 0;
  for (var i = 0; i < needle.length; i++) {
    for (var j = 0; j < hay.length; j++) {
      var k = 0;
      while (i + k < needle.length && j + k < hay.length && needle.charAt(i + k) === hay.charAt(j + k)) k++;
      if (k > best) best = k;
    }
    if (best === needle.length) break;
  }
  return best;
}
function relevance(title, kw) {
  var t = normText(title);
  // ★ 去空格形态：标题写「进击的巨人 最终季」而查询是「进击的巨人最终季」时，
  //   子串匹配会失败 ⇒ 再拿无空格形态比一次，命中即算完全命中。
  var tf = t.replace(/ /g, '');
  function has(w) { return t.indexOf(w) >= 0 || tf.indexOf(String(w).replace(/ /g, '')) >= 0; }
  var raw = normText(kw).split(' ');
  var all = [];
  for (var ai = 0; ai < raw.length; ai++) if (raw[ai].length >= 2) all.push(raw[ai]);
  if (!all.length) return { tier: 2, score: 1, matched: 0, total: 0 };
  // 必选词决定分母；全是可选词时退回用它们当必选，避免「三体 4K」变成无条件放行
  var required = [];
  for (var ri = 0; ri < all.length; ri++) if (!isOptional(all[ri])) required.push(all[ri]);
  var terms = required.length ? required : all;

  var hitCnt = 0;
  for (var h1 = 0; h1 < terms.length; h1++) if (has(terms[h1])) hitCnt++;
  if (hitCnt === terms.length) return { tier: 2, score: 1, matched: hitCnt, total: terms.length };

  var sum = 0, matchedChars = 0, reliedOnCJK = false, perTerm = [];
  for (var w = 0; w < terms.length; w++) {
    var word = terms[w];
    if (has(word)) {
      sum += 1;
      matchedChars += cjkChars(word).length;
      perTerm.push(1);
      continue;
    }
    var cs = cjkChars(word);
    if (!cs.length) { perTerm.push(0); continue; }   // 拉丁词不打折
    reliedOnCJK = true;
    var run = longestCommonRun(tf, cs.join(''));
    matchedChars += run;
    var s = run / cs.length;
    sum += s;
    perTerm.push(s);
  }
  var score = sum / terms.length;
  // 最长（最有信息量）的词自己也得达标
  var longestIdx = 0;
  for (var li = 1; li < terms.length; li++) if (terms[li].length > terms[longestIdx].length) longestIdx = li;
  var longestScore = perTerm[longestIdx] || 0;
  // 门槛分两套：靠汉字打折 0.5 就够（一个汉字≈一个语素）；纯拉丁要 0.6，
  // 否则 "breaking bad" 会把 "Breaking Dawn" 捞进来
  var THRESH = reliedOnCJK ? 0.5 : 0.6;
  var charsOk = !reliedOnCJK ? true : (matchedChars >= 2 || score >= 0.999);
  if (score >= THRESH && longestScore >= 0.5 && charsOk) {
    return { tier: 1, score: Math.round(score * 1000) / 1000, matched: hitCnt, total: terms.length };
  }
  return { tier: 0, score: Math.round(score * 1000) / 1000, matched: hitCnt, total: terms.length };
}
function relevant(title, kw) { return relevance(title, kw).tier > 0; }

/* 从关键词里挑「最有信息量的词」，用于站点搜不到时的退路重查 */
function distinctiveTerm(kw) {
  var raw = normText(kw).split(' ');
  var all = [], req = [], i;
  for (i = 0; i < raw.length; i++) if (raw[i].length >= 2) all.push(raw[i]);
  for (i = 0; i < all.length; i++) if (!isOptional(all[i])) req.push(all[i]);
  var ps = req.length ? req : all;
  if (!ps.length) return '';
  ps.sort(function (a, b) {
    var d = cjkChars(b).length - cjkChars(a).length;
    return d !== 0 ? d : b.length - a.length;
  });
  return ps[0];
}
// 结尾的「季 / 集 / 版 / 字幕」类限定词：站点常把它们当整串的一部分而搜空
var TAIL_QUALIFIERS = /(最终季|前传|后传|第[一二三四五六七八九十\d]+[季集部章]|全\d+[集季部]|合集|套装|完整版|未删减|剧场版|番外篇?|特别篇|中文字幕?|字幕组|内嵌字幕|高清|超清|蓝光|在线观看?|下载)$/;
function retryQueries(kw) {
  var out = [], seen = {}, base = normText(kw);
  seen[base] = 1;
  function push(q) {
    var nq = normText(q);
    if (!nq || seen[nq]) return;
    seen[nq] = 1;
    out.push(nq);
  }
  var raw = base.split(' ');
  var all = [], req = [], i;
  for (i = 0; i < raw.length; i++) if (raw[i].length >= 2) all.push(raw[i]);
  for (i = 0; i < all.length; i++) if (!isOptional(all[i])) req.push(all[i]);
  if (req.length > 1) push(distinctiveTerm(kw));
  var scan = req.length ? req : all;
  for (i = 0; i < scan.length; i++) {
    var w = scan[i];
    if (w.length < 5) continue;
    // 只对含汉字的长词做「切尾 / 取前段」：拉丁词从中间截断会造出 "break" 这类无意义片段
    if (!cjkChars(w).length) continue;
    var stripped = w.replace(TAIL_QUALIFIERS, '');
    if (stripped && stripped !== w && stripped.length >= 3) push(stripped);
    var cut = w.slice(0, Math.max(3, Math.ceil(w.length * 0.6)));
    if (cut.length >= 3 && cut !== stripped) push(cut);
  }
  return out;
}

/* ---------------- 体积 / 时间 ---------------- */
var SIZE_UNITS = { B: 1, KB: 1024, KIB: 1024, MB: 1048576, MIB: 1048576, GB: 1073741824, GIB: 1073741824, TB: 1099511627776 };
function parseSizeText(s) {
  var m = String(s == null ? '' : s).match(/([\d.]+)\s*(B|KB|KiB|MB|MiB|GB|GiB|TB)/i);
  if (!m) return 0;
  return Math.round(parseFloat(m[1]) * (SIZE_UNITS[m[2].toUpperCase()] || 1));
}
function parseSize(s) {
  var m = String(s == null ? '' : s).match(/([\d.]+)\s*([KMGT]i?B)/i);
  if (!m) return 0;
  var unit = m[2].toUpperCase().replace('IB', 'B');
  var mult = { B: 1, KB: 1024, MB: 1048576, GB: 1073741824, TB: 1099511627776 }[unit] || 1;
  return Math.round(parseFloat(m[1]) * mult);
}
function humanSize(n) {
  var v = Number(n) || 0;
  if (v <= 0) return '-';
  var u = ['B', 'KB', 'MB', 'GB', 'TB'];
  var i = 0;
  while (v >= 1024 && i < u.length - 1) { v /= 1024; i++; }
  return v.toFixed(v >= 100 ? 0 : v >= 10 ? 1 : 2) + u[i];
}
function parseDateCN(s) {
  var m = String(s || '').match(/(\d{4})[\/-](\d{2})[\/-](\d{2})(?:\s+(\d{2}):(\d{2}))?/);
  if (!m) return null;
  return new Date(+m[1], +m[2] - 1, +m[3], +(m[4] || 0), +(m[5] || 0)).getTime();
}

/* ---------------- 反爬壳解码 ---------------- */
/* 一批中文磁力站不直接吐 HTML，而是把整页塞进 JS 用 document.write 输出。
   直接取到的是空壳（无 .search-item、无 magnet），极易误判成「站点挂了」。
   这里等价移植木风搜 APK 的 e2/r.t() 与 e2/r.r()，认两种壳：
     Base64 壳：document.write(Base64.decode('…'));
     atob 壳  ：document.write(decodeURIComponent(window.atob("…")));
   无壳页面逐字节原样返回；壳里数据坏掉时不抛异常、不吞页面。 */
var SHELL_B64_RE = /document\.write\(\s*Base64\.decode\(\s*(['"])([\s\S]*?)\1\s*\)\s*\)\s*;?/i;
var SHELL_ATOB_RE = /document\.write\(\s*decodeURIComponent\(\s*window\.atob\(\s*(['"])([\s\S]*?)\1\s*\)\s*\)\s*\)\s*;?/i;
function hasAntiScrapeShell(html) {
  var s = String(html || '');
  return SHELL_B64_RE.test(s) || SHELL_ATOB_RE.test(s);
}
function b64ToUtf8(b) {
  var bin = atob(String(b).replace(/\s+/g, ''));
  try { return decodeURIComponent(escape(bin)); } catch (e) { return bin; }
}
function unshield(html) {
  var s = String(html == null ? '' : html);
  if (!s) return s;
  for (var guard = 0; guard < 4; guard++) {
    var hit = false;
    var a = s.match(SHELL_ATOB_RE);
    if (a) {
      try {
        var decoded = b64ToUtf8(a[2]);
        var out = decoded;
        try { out = decodeURIComponent(decoded); } catch (e2) { /* 已经是明文，忽略 */ }
        s = s.slice(0, a.index) + out + s.slice(a.index + a[0].length);
        hit = true;
      } catch (e3) { /* 解不开就保持原样 */ }
    }
    if (!hit) {
      var b = s.match(SHELL_B64_RE);
      if (b) {
        try {
          var o2 = b64ToUtf8(b[2]);
          s = s.slice(0, b.index) + o2 + s.slice(b.index + b[0].length);
          hit = true;
        } catch (e4) { /* 同上 */ }
      }
    }
    if (!hit) break;
  }
  return s;
}

/* ---------------- 分类 ---------------- */
/* 多类型源会把分类写进结果的 cat 字段（Knaben 的面包屑 / Nyaa 的 c= / BT4G 的 description）。
   这里统一归成 7 个中文大类，前端按此筛选。归不了就不给（前端不隐藏，只是不参与筛选）。 */
var TYPE_LIST = ['影视', '剧集', '番剧', '音乐', '有声书', '书籍', '漫画'];
var TYPE_RULES = [
  { t: '番剧', re: /番剧|anime|动画|动漫/i },
  { t: '有声书', re: /有声书|audiobook/i },
  { t: '音乐', re: /音乐|audio|music|lossless|mp3|flac|无损/i },
  { t: '漫画', re: /漫画|comic|manga/i },
  { t: '书籍', re: /书籍|图书|电子书|ebook|book|magazine|杂志|文学|轻小说|技术书/i },
  { t: '剧集', re: /剧集|电视剧|tv|series|episode|美剧|综艺/i },
  { t: '影视', re: /影视|电影|movie|film|movies|4k/i }
];
function catType(cat, title) {
  var s = String(cat || '') + ' ' + String(title || '');
  for (var i = 0; i < TYPE_RULES.length; i++) if (TYPE_RULES[i].re.test(s)) return TYPE_RULES[i].t;
  return '';
}

/* ============================================================
   1. apibay（The Pirate Bay 官方 JSON API）— 直连
   ⚠ 中文关键词被服务端忽略并返回 100 条热门 ⇒ 必须相关性过滤
   ⚠ 走代理会 403 ⇒ 只直连
   ============================================================ */
function parseApibay(body, kw) {
  var d;
  try { d = JSON.parse(body); } catch (e) { throw new Error('apibay 响应非 JSON'); }
  if (!Array.isArray(d)) throw new Error('apibay 响应格式异常');
  if (!d.length || d[0].id === '0') return [];
  var out = [];
  for (var i = 0; i < d.length; i++) {
    var x = d[i];
    if (!x || !x.info_hash) continue;
    if (!relevant(x.name, kw)) continue;
    out.push({
      title: x.name,
      magnet: buildMagnet(x.info_hash, x.name),
      size: Number(x.size) || 0,
      sizeText: humanSize(x.size),
      seeders: Number(x.seeders) || 0,
      leechers: Number(x.leechers) || 0,
      time: Number(x.added) ? Number(x.added) * 1000 : null,
      source: 'apibay', sourceLabel: 'TPB',
      detail: 'https://thepiratebay.org/description.php?id=' + x.id
    });
  }
  return out;
}

/* ============================================================
   2. dmhy 动漫花园 — 需代理；列表页第 4 列直出 magnet
   列序：日期 | 分类 | 标题 | 磁链 | 大小 | 种子 | 下载 | 完成 | 发布人
   ⚠ 部分条目的 btih 是 32 位 base32（同 dmhy 同一行同时给出两种写法可对照）
   ============================================================ */
function parseDmhy(body, kw) {
  var rows = String(body).match(/<tr[^>]*>[\s\S]*?<\/tr>/g) || [];
  var out = [];
  for (var i = 0; i < rows.length; i++) {
    var row = rows[i];
    if (row.indexOf('magnet:') < 0) continue;
    var tds = row.match(/<td[^>]*>[\s\S]*?<\/td>/g) || [];
    if (tds.length < 9) continue;
    var title = txt(tds[2]);
    if (!title || !relevant(title, kw)) continue;
    var mags = row.match(/magnet:\?xt=urn:btih:[A-Za-z0-9]+[^"'\s<]*/g) || [];
    if (!mags.length) continue;
    var sizeText = txt(tds[4]);
    var seedRaw = txt(tds[5]);
    var lm = tds[2].match(/href="(\/topics\/view\/[^"]+)"/);
    out.push({
      title: title,
      magnet: cleanMagnet(mags[0], title),
      size: parseSizeText(sizeText),
      sizeText: sizeText,
      seeders: /^\d+$/.test(seedRaw) ? Number(seedRaw) : null,
      leechers: null,
      time: parseDateCN(txt(tds[0])),
      cat: '番剧',
      source: 'dmhy', sourceLabel: '动漫花园',
      detail: lm ? 'https://share.dmhy.org' + lm[1] : null
    });
  }
  return out;
}

/* ============================================================
   3. mikanani 蜜柑计划 — 需代理；RSS 无 magnet，须进详情页
   ============================================================ */
function parseMikanList(body, kw) {
  var items = String(body).match(/<item>[\s\S]*?<\/item>/g) || [];
  var out = [];
  for (var i = 0; i < items.length; i++) {
    var it = items[i];
    function pick(tag) {
      var m = it.match(new RegExp('<' + tag + '[^>]*>([\\s\\S]*?)</' + tag + '>'));
      return m ? m[1].replace(/<!\[CDATA\[|\]\]>/g, '').trim() : '';
    }
    var title = pick('title');
    var link = pick('link');
    if (!title || !link || !relevant(title, kw)) continue;
    var lenM = it.match(/<contentLength>(\d+)<\/contentLength>/);
    var sizeM = pick('description').match(/\[([\d.]+\s*[KMGT]i?B)\]/i);
    out.push({
      title: title, detail: link,
      size: lenM ? Number(lenM[1]) : 0,
      sizeText: sizeM ? sizeM[1] : humanSize(lenM ? lenM[1] : 0),
      time: Date.parse(pick('pubDate')) || null,
      cat: '番剧',
      source: 'mikan', sourceLabel: '蜜柑计划'
    });
  }
  return out;
}
function parseMikanDetail(html, item) {
  var m = String(html).match(/magnet:\?xt=urn:btih:[A-Za-z0-9]+[^"'\s<]*/);
  if (!m) return null;
  return {
    title: item.title, magnet: cleanMagnet(m[0], item.title),
    size: item.size || 0, sizeText: item.sizeText || '-',
    seeders: null, leechers: null, time: item.time || null,
    cat: '番剧',
    source: 'mikan', sourceLabel: '蜜柑计划', detail: item.detail
  };
}

/* ============================================================
   4. btbtla BT影视 — 直连；三级链路 搜索 → 详情 → tdown → magnet
   ============================================================ */
function parseBtbtlaList(body, kw) {
  var hits = [];
  var re = /<a href="\/detail\/(\d+)\.html"[^>]*title="([^"]*)"[^>]*>/g;
  var m;
  while ((m = re.exec(String(body)))) {
    if (!relevant(m[2], kw)) continue;
    hits.push({ id: m[1], title: m[2] });
  }
  var seen = {};
  var uniq = [];
  for (var i = 0; i < hits.length; i++) {
    if (seen[hits[i].id]) continue;
    seen[hits[i].id] = 1;
    uniq.push(hits[i]);
  }
  return uniq.slice(0, 5);
}
function parseBtbtlaDetail(body) {
  var ids = [];
  var re = /\/tdown\/(\d+)\.html/g;
  var m;
  while ((m = re.exec(String(body)))) {
    if (ids.indexOf(m[1]) < 0) ids.push(m[1]);
  }
  return ids.slice(0, 6);
}
function parseBtbtlaTdown(body) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  var t = String(body).match(/<title[^>]*>([^<]*)<\/title>/);
  var name = t ? t[1].replace(/[-\s]*BT影视.*$/, '').replace(/&#43;/g, '+').replace(/&amp;/g, '&').trim() : '';
  return { hash: m[1], name: name };
}

/* ============================================================
   5. 种子搜 zhongziso — 需代理；列表页直接带 magnet（最快 ~1s）
   ============================================================ */
function parseZhongziso(body, kw) {
  var blocks = String(body).split('<table class="table table-bordered table-striped">').slice(1);
  var out = [];
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var m = b.match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
    if (!m) continue;
    var t = b.match(/\/info-[0-9a-f]{40}">([\s\S]*?)<\/h4>/);
    var title = t ? txt(t[1]) : '';
    if (!title || !relevant(title, kw)) continue;
    var sizeText = (b.match(/大小：<strong>([^<]+)<\/strong>/) || [, ''])[1].trim();
    var heat = (b.match(/热度：<strong>([^<]+)<\/strong>/) || [, ''])[1].trim();
    var date = (b.match(/创建日期：<strong>([^<]+)<\/strong>/) || [, ''])[1].trim();
    out.push({
      title: title,
      magnet: buildMagnet(m[1], title),
      size: parseSizeText(sizeText), sizeText: sizeText || '-',
      seeders: null, leechers: null,
      heat: /^\d+$/.test(heat) ? Number(heat) : null,
      time: date ? (Date.parse(date + 'T00:00:00') || null) : null,
      source: 'zhongziso', sourceLabel: '种子搜',
      detail: 'https://zhongziso.com/info-' + m[1]
    });
  }
  return out;
}

/* ============================================================
   6. 种子吧 zzb — 直连；搜索参数 base64，磁力在 /seed/<id>
   ⚠ 磁力在 <a href> 里，不在 <textarea>（后者显示「该链接已经被屏蔽」）
   ============================================================ */
function parseZzbList(body, kw) {
  var out = [];
  var blocks = String(body).split('<li class="media">').slice(1);
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var a = b.match(/<a href="\/seed\/([A-Za-z0-9]+)" title="([^"]*)"/);
    if (!a) continue;
    var title = txt(a[2]);
    if (!title || !relevant(title, kw)) continue;
    var sizeText = (b.match(/大小：<span class="s_b">([^<]+)<\/span>/) || [, ''])[1].trim();
    var date = (b.match(/日期：<span class="s_b">([^<]+)<\/span>/) || [, ''])[1].trim();
    out.push({ id: a[1], title: title, sizeText: sizeText, date: date });
  }
  return out.slice(0, 10);
}
function parseZzbDetail(body, item) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSizeText(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null, leechers: null,
    time: item.date ? (Date.parse(item.date + 'T00:00:00') || null) : null,
    source: 'zzb', sourceLabel: '种子吧',
    detail: 'https://zzb10.vip/seed/' + item.id
  };
}

/* ============================================================
   7. Sobt — 直连；搜索 /q/<base64 去padding>，磁力在 /doc/<id>.html
   ============================================================ */
function parseSobtList(body, kw) {
  var out = [];
  var blocks = String(body).split('<div class="search-item">').slice(1);
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var a = b.match(/<h3><a href="\/doc\/([A-Za-z0-9]+)\.html">([\s\S]*?)<\/a><\/h3>/);
    if (!a) continue;
    var title = txt(a[2]);
    if (!title || !relevant(title, kw)) continue;
    var sizeText = (b.match(/文件大小：<b[^>]*>([^<]+)<\/b>/) || [, ''])[1].trim();
    var heat = (b.match(/下载热度：<b>([^<]+)<\/b>/) || [, ''])[1].trim();
    var date = (b.match(/创建时间： <b>([^<]+)<\/b>/) || [, ''])[1].trim();
    out.push({ id: a[1], title: title, sizeText: sizeText, heat: heat, date: date });
  }
  return out.slice(0, 10);
}
function parseSobtDetail(body, item) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSizeText(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null,
    heat: /^\d+$/.test(item.heat) ? Number(item.heat) : null,
    time: item.date ? (Date.parse(item.date + 'T00:00:00') || null) : null,
    source: 'sobt', sourceLabel: 'Sobt',
    detail: 'https://sobt11.vip/doc/' + item.id + '.html'
  };
}

/* ============================================================
   8. 找磁力 zhaocili — 已停用（2026-10-23 复测六镜像 /search 全 500）
   解析器保留：站点恢复后把 enabled 去掉即可参与
   ⚠ 该站对部分词（实测「三体」）返回 5000+ 条完全无关的 SEO 结果 ——
     靠 relevant() 全滤空是正确行为，别为它放宽过滤。
   ============================================================ */
var MIRRORS = [1000, 2000, 3000, 4000, 5000, 6000];
var mirrorTurn = 0;
function zhaociliBase() {
  var n = MIRRORS[mirrorTurn++ % MIRRORS.length];
  return 'https://www.' + n + 'zhaocili.xyz';
}
function parseZhaociliList(body, kw) {
  var out = [];
  var blocks = String(body).split('<a href="/detail/').slice(1);
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var id = (b.match(/^([A-Za-z0-9_\-]+)\.html/) || [])[1];
    if (!id) continue;
    var t = b.match(/class="block text-white[^"]*"[^>]*>\s*([\s\S]{0,300}?)\s*<\/span>/);
    var title = t ? txt(t[1]) : '';
    if (!title || !relevant(title, kw)) continue;
    var sizeText = (b.match(/<span>([\d.]+\s*[KMGT]B)<\/span>/) || [, ''])[1].trim();
    var date = (b.match(/<span>(\d{4}-\d{2}-\d{2})<\/span>/) || [, ''])[1].trim();
    out.push({ id: id, title: title, sizeText: sizeText, date: date });
  }
  return out.slice(0, 10);
}
function parseZhaociliDetail(body, item, base) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSizeText(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null, leechers: null,
    time: item.date ? (Date.parse(item.date + 'T00:00:00') || null) : null,
    source: 'zhaocili', sourceLabel: '找磁力',
    detail: base + '/detail/' + item.id + '.html'
  };
}

/* ============================================================
   9. 磁力蜘蛛 btfox11.top — POST / wd=<原始关键词> → 302 /s?wd=...
   列表 .item → /info/<id>，磁力在详情页
   ★ 这一站要**原始关键词**，不是 base64（实测 b64 → 200 但 0 结果；raw → 12 结果）
   ============================================================ */
function parseBtfoxList(body, kw) {
  var html = unshield(body);
  var out = [];
  var blocks = html.split('<div class="item">').slice(1);
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var a = b.match(/<a href="\/info\/([A-Za-z0-9]+)" title="([^"]*)"/);
    if (!a) continue;
    var title = txt(a[2]);
    if (!title || !relevant(title, kw)) continue;
    var note = (b.match(/<div class="threadlist_note">([\s\S]*?)<\/div>/) || [, ''])[1];
    var sizeText = (note.match(/([\d.]+\s*[KMGT]i?B)/i) || [, ''])[1].trim();
    var date = (note.match(/(\d{4}-\d{2}-\d{2})/) || [, ''])[1].trim();
    out.push({ id: a[1], title: title, sizeText: sizeText, date: date });
  }
  return out.slice(0, 10);
}
function parseBtfoxDetail(body, item) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSize(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null, leechers: null,
    time: item.date ? (Date.parse(item.date + 'T00:00:00') || null) : null,
    source: 'btfox', sourceLabel: '磁力蜘蛛',
    detail: 'https://btfox11.top/info/' + item.id
  };
}

/* ============================================================
   10. ØMagnet 0mag.me — POST / q=<原始关键词> → 302 /search?q=...
   ★ 详情链接是 /!<id>，http 会 301 到 https，必须用 https 直连
   ============================================================ */
function parseOmagnetList(body, kw) {
  var html = unshield(body);
  var out = [];
  var re = /<tr>\s*<td>\s*<a href="[^"]*?!([A-Za-z0-9]+)"[^>]*>([\s\S]*?)<\/a>\s*<\/td>\s*<td class="td-size">([^<]*)<\/td>/g;
  var m;
  while ((m = re.exec(html))) {
    // 标题优先用 <p class="sample">（完整原名），否则用 <b> 拼起来的加粗词
    var inner = m[2];
    var sample = (inner.match(/<p class="sample">([\s\S]*?)<\/p>/) || [, ''])[1];
    var title = txt(sample || inner);
    if (!title || !relevant(title, kw)) continue;
    out.push({ id: m[1], title: title, sizeText: (m[3] || '').trim() });
  }
  return out.slice(0, 10);
}
function parseOmagnetDetail(body, item) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSize(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null, leechers: null, time: null,
    source: 'omagnet', sourceLabel: 'ØMagnet',
    detail: 'https://0mag.me/!' + item.id
  };
}

/* ============================================================
   11. 磁力吧 clb13.vip — GET /s/<base64url>，磁力在 /detail/<id>
   ★ 这个站要代理（直连 000）
   ============================================================ */
function parseClbList(body, kw) {
  var html = unshield(body);
  var out = [];
  var blocks = html.split('<div class="search-item">').slice(1);
  for (var i = 0; i < blocks.length; i++) {
    var b = blocks[i];
    var a = b.match(/<div class="item-title">\s*<h3>\s*<a href="\/detail\/([A-Za-z0-9]+)"[^>]*>([\s\S]*?)<\/a>/);
    if (!a) continue;
    var title = txt(a[2]);
    if (!title || !relevant(title, kw)) continue;
    var bar = (b.match(/<div class="item-bar">([\s\S]*?)<\/div>/) || [, ''])[1];
    var sizeText = (bar.match(/文件大小：\s*<b[^>]*>([^<]+)<\/b>/) || [, ''])[1].trim();
    var date = (bar.match(/创建时间：\s*<b>([^<]+)<\/b>/) || [, ''])[1].trim();
    var heat = (bar.match(/下载热度：\s*<b>([^<]+)<\/b>/) || [, ''])[1].trim();
    out.push({ id: a[1], title: title, sizeText: sizeText, date: date, heat: heat });
  }
  return out.slice(0, 10);
}
function parseClbDetail(body, item) {
  var m = String(body).match(/magnet:\?xt=urn:btih:([A-Fa-f0-9]{40})/);
  if (!m) return null;
  return {
    title: item.title, magnet: buildMagnet(m[1], item.title),
    size: parseSize(item.sizeText), sizeText: item.sizeText || '-',
    seeders: null, leechers: null,
    heat: /^\d+$/.test(item.heat) ? Number(item.heat) : null,
    time: item.date ? (Date.parse(item.date + 'T00:00:00') || null) : null,
    source: 'clb', sourceLabel: '磁力吧',
    detail: 'https://clb13.vip/detail/' + item.id
  };
}

/* ============================================================
   12. 大白菜 dabaicai（私有聚合接口，吸收自木风搜 base.apk）
   ★ 关键词是 RC4 + hex，不是 URL 编码
   ★ 列表页直接含 magnet，无需详情页；p 是「往前翻多少页」，p=-1 拿三页量再去重
   ★ 必须带 Cookie rz81px=... 否则限流；域名由远程配置下发（主备两个）
   ============================================================ */
var DABAICAI_HOSTS = [
  'https://tks.aneurooi20260727.top',
  'https://66be36.aneurooi20260727.top'
];
var DABAICAI_COOKIE = 'rz81px=nnqp6jomv3lvu';
function parseDabaicai(body, kw) {
  var out = [];
  var seen = {};
  // 同一条会在返回体里出现多次（服务端拼了多页），必须按 hash 去重
  var re = /<li class="list-group-item">([^\n<]+)[\s\S]{0,120}?urn:btih:([0-9A-Za-z]{32,40})/g;
  var m;
  while ((m = re.exec(String(body)))) {
    var title = txt(m[1]);
    var hash = normalizeHash(m[2]);
    if (!title || !hash || seen[hash]) continue;
    if (!relevant(title, kw)) continue;
    seen[hash] = 1;
    out.push({ hash: hash, title: title });
  }
  return out;
}

/* ============================================================
   13. knaben — 元搜索索引（聚合 TPB/YTS/EZTV/Nyaa/Glodls 等 17 个 tracker）
   ★ 覆盖最全：一次查询同时返回 影视/音乐/有声书/电子书/漫画/番剧，行内自带分类面包屑
   ★ 分类是路径数字：/search/<kw>/<catId>/<page>/<sort>
   ★ 必须用**子分类**：父分类 9000000(Books) 搜 sapiens 只回 1 行，
     而子分类 9001000(EBooks) 回 15 行 —— 父分类不是超集，反而是残缺索引
   ★ 关键词必须 URL 编码（中文直接传），直连可用，不需要代理
   ============================================================ */
var KNABEN_CATS = [
  { id: '3001000', name: '电影' },
  { id: '3003000', name: '电影4K' },
  { id: '2001000', name: '剧集' },
  { id: '1001000', name: '音乐MP3' },
  { id: '1002000', name: '音乐无损' },
  { id: '1003000', name: '有声书' },
  { id: '9001000', name: '电子书' },
  { id: '9002000', name: '漫画' },
  { id: '9003000', name: '杂志' },
  { id: '6001000', name: '番剧' }
];
/* 解析 knaben 结果行（表结构固定：data-id=infoHash，title=标题，面包屑=分类） */
function parseKnaben(html) {
  var out = [];
  var src = String(html);
  // ★ 必须锚在 data-id（40 位 hex infoHash）上：比按类名切更稳，且顺手拿到 hash
  var rowRe = /<tr class="text-nowrap border-start" data-id="([0-9a-f]{40})"[\s\S]*?<\/tr>/g;
  var m;
  while ((m = rowRe.exec(src))) {
    var seg = m[0];
    var hash = m[1];
    // ★ 标题在 <a title="...">：直接取属性值，避免把内层 svg/span 一起吃进去
    var title = clean(decodeEnt((seg.match(/<td class="text-wrap w-100"><a title="([^"]*)"/) || [, ''])[1]));
    if (!title) continue;
    var crumbs = [];
    var cr = /href="\/browse\/\d+\/1"[^>]*>\s*([^<]{2,24}?)\s*</g;
    var cm;
    while ((cm = cr.exec(seg))) crumbs.push(cm[1]);
    var cat = crumbs.join(' > ');
    // 体积/日期/做种都在 title 或裸 <td> 里；做种数有两种写法（彩色 / 裸 td），都要认
    var size = decodeEnt((seg.match(/<td title="\d+ Bytes">([^<]*)<\/td>/) || [, ''])[1]);
    var date = (seg.match(/<td title="(\d{4}-\d{2}-\d{2}) [\d:]+">/) || [, ''])[1];
    var seed = null, leech = null;
    var colored = seg.match(/<td style="color: #[0-9a-f]+">\s*(\d+)\s*<\/td>\s*<td style="color: #[0-9a-f]+">\s*(\d+)\s*<\/td>/i);
    if (colored) { seed = Number(colored[1]); leech = Number(colored[2]); }
    else {
      var plain = seg.match(/<\/td>\s*<td>\s*(\d+)\s*<\/td>\s*<td>\s*(\d+)\s*<\/td>\s*<td class="d-sm-none/);
      if (plain) { seed = Number(plain[1]); leech = Number(plain[2]); }
    }
    out.push({ hash: hash, title: title, cat: cat, size: size, date: date, seed: seed, leech: leech });
  }
  return out;
}

/* ============================================================
   14. Nyaa — 番剧主力（也是漫画/轻小说/音乐的亚洲向仓库）
   ★ 分类是 URL 段：c=1_0 番剧 · 2_0 音乐 · 3_0 文学
   ★ 列表页**直接带 magnet**；**需代理**
   ★ 单分类超时必须自己收紧：番剧大类服务端要 21s，音乐/文学只要 2.5s
   ============================================================ */
var NYAA_CATS = [
  { c: '1_0', name: '番剧' },
  { c: '2_0', name: '音乐' },
  { c: '3_0', name: '文学' }
];
function parseNyaa(html, kw, catName) {
  var out = [];
  var src = String(html);
  var rowRe = /<tr class="(?:default|success|danger)">([\s\S]*?)<\/tr>/g;
  var m;
  while ((m = rowRe.exec(src))) {
    var seg = m[1];
    var mag = (seg.match(/href="(magnet:\?xt=urn:btih:[^"]+)"/) || [, ''])[1];
    if (!mag) continue;
    var hash = hashFromMagnet(decodeEnt(mag));
    if (!hash) continue;
    // ★ 标题优先取 view 链接的 title 属性（完整），退而取链接文本
    var title = clean(decodeEnt(
      (seg.match(/<a href="\/view\/\d+"[^>]*title="([^"]*)"/) || [, ''])[1] ||
      (seg.match(/<a href="\/view\/\d+"[^>]*>([^<]*)</) || [, ''])[1]
    ));
    if (!title) continue;
    if (kw && !relevant(title, kw)) continue;
    var tds = [];
    var tdRe = /<td class="text-center"[^>]*>([\s\S]*?)<\/td>/g;
    var tm;
    while ((tm = tdRe.exec(seg))) tds.push(tm[1]);
    var size = '';
    for (var i = 0; i < tds.length; i++) if (/[KMGT]i?B/.test(tds[i])) { size = clean(tds[i]); break; }
    var nums = [];
    for (var j = 0; j < tds.length; j++) { var c = clean(tds[j]); if (/^\d+$/.test(c)) nums.push(c); }
    out.push({
      hash: hash, title: title, catName: catName || '番剧', size: size,
      seed: nums.length >= 3 ? Number(nums[nums.length - 3]) : null,
      leech: nums.length >= 3 ? Number(nums[nums.length - 2]) : null
    });
  }
  return out;
}

/* ============================================================
   15. BT4G — 元搜索索引（列表自带 magnet，且**对中文关键词有效**）
   ★ RSS 模式最省事：<item> 里 title + <link> 就是 magnet，还带 pubDate
   ★ category 参数只有 audio 实测生效，其余值一律 0 条 ⇒ **不要传 category**
   ============================================================ */
function parseBt4g(body, kw) {
  var items = [];
  var seen = {};
  var src = String(body);
  var re = /<item>([\s\S]*?)<\/item>/g;
  var m;
  while ((m = re.exec(src))) {
    var seg = m[1];
    var title = clean(decodeEnt((seg.match(/<title>([\s\S]*?)<\/title>/) || [, ''])[1]));
    var mag = clean(decodeEnt((seg.match(/<link>([\s\S]*?)<\/link>/) || [, ''])[1]));
    var hash = hashFromMagnet(mag);
    if (!title || !hash || seen[hash]) continue;
    if (kw && !relevant(title, kw)) continue;
    seen[hash] = 1;
    // description CDATA 里是「体积<br>类型<br>infoHash」，顺手把类型当分类带出
    var desc = (seg.match(/<!\[CDATA\[([\s\S]*?)\]\]>/) || [, ''])[1];
    var dparts = desc.split(/<br\s*\/?>/);
    var sizeTxt = '', catName = '';
    for (var i = 0; i < dparts.length; i++) {
      var p = clean(dparts[i]);
      if (!sizeTxt && /[KMGT]i?B/i.test(p)) sizeTxt = p;
      if (!catName && /^(Movie|TV|Audio|Book|Anime|Other|Music|Audiobook)/i.test(p)) catName = p;
    }
    var date = (seg.match(/<pubDate>([^<]+)<\/pubDate>/) || [, ''])[1];
    items.push({
      hash: hash, title: title,
      magnet: buildMagnet(hash, title),
      size: parseSize(sizeTxt), sizeText: sizeTxt || '-',
      seeders: null, leechers: null,      // RSS 不返回做种数（搜完靠自动检测补）
      time: date ? (Date.parse(date) || null) : null,
      cat: catName,
      source: 'bt4g', sourceLabel: 'BT4G',
      detail: 'https://bt4gprx.com/search?q=' + enc(kw)
    });
  }
  return items;
}

/* ============================================================
   16. AniToSho — 番剧索引（聚合 Nyaa，**直连可用**，含 32 位 base32 magnet）
   ★ 坑：magnet 里 btih 可能是 base32（F7JBGPZ…）—— hashFromMagnet 已归一化
   ============================================================ */
function parseAnimetosho(body, kw) {
  var items = [];
  var seen = {};
  var src = String(body);
  var re = /<div class="home_list_entry[^"]*"[^>]*>([\s\S]*?)(?=<div class="home_list_entry|<div class="home_list_datesep|<\/div><\/div>)/g;
  var m;
  while ((m = re.exec(src))) {
    var seg = m[0];
    var title = clean(decodeEnt((seg.match(/<div class="link"><a[^>]*>([^<]*)</) || [, ''])[1]));
    var mag = decodeEnt((seg.match(/href="(magnet:\?xt=urn:btih:[^"]+)"/) || [, ''])[1]);
    var hash = mag ? hashFromMagnet(mag) : null;
    if (!title || !hash || seen[hash]) continue;
    if (kw && !relevant(title, kw)) continue;
    seen[hash] = 1;
    var sizeTxt = clean((seg.match(/<div class="size"[^>]*>([^<]*)</) || [, ''])[1]);
    items.push({
      hash: hash, title: title,
      magnet: buildMagnet(hash, title),
      size: parseSize(sizeTxt), sizeText: sizeTxt || '-',
      seeders: null, leechers: null, time: null,
      cat: '番剧',
      source: 'animetosho', sourceLabel: 'AniToSho',
      detail: 'https://animetosho.org/search?q=' + enc(kw)
    });
  }
  return items;
}

/* ============================================================
   17. EZTV — 美剧专用（官方 JSON API，做种数/体积/IMDB 都齐）
   ★ **API 不支持关键词搜索**（q/search/keywords/title 全被忽略）⇒ 拉最新 100 条本地过滤
   ============================================================ */
function parseEztv(body, kw) {
  var d;
  try { d = JSON.parse(body); } catch (e) { throw new Error('EZTV 响应非 JSON'); }
  if (!d || !Array.isArray(d.torrents)) throw new Error('EZTV 响应格式异常');
  var out = [], seen = {};
  for (var i = 0; i < d.torrents.length; i++) {
    var t = d.torrents[i] || {};
    var title = clean(t.title);
    var hash = normalizeHash(t.hash);
    if (!title || !hash || seen[hash]) continue;
    if (kw && !relevant(title, kw)) continue;
    seen[hash] = 1;
    out.push({
      hash: hash, title: title,
      magnet: buildMagnet(hash, title),
      size: Number(t.size_bytes) || 0,
      sizeText: humanSize(t.size_bytes),
      seeders: Number(t.seeds) || 0,
      leechers: Number(t.peers) || 0,
      time: t.date_released_unix ? Number(t.date_released_unix) * 1000 : null,
      cat: '美剧',
      source: 'eztv', sourceLabel: 'EZTV',
      detail: 'https://eztvx.to/search/' + enc(kw)
    });
  }
  return out;
}

/* ============================================================
   18. JavDB — ★ 唯一「按番号精确查」的源（2026-11-01 与电脑版 mx 对齐并入）
   ★★ 和其它 17 个源的本质区别：别的源是「按关键词全文搜」，javdb 是「按番号精确查」。
      ⇒ 关键词里识别不出番号（纯人名、纯片名）时**必须直接返回空、不发请求** ——
        否则每次搜片名都要白等一次超时，还会被统计成「源失败」。
   ★ 磁力在**详情页**不在搜索页：搜索页只有条目与评分，磁力在 /v/<id> 里：
      <div class="item odd" data-rank="0" data-size="10060" data-files="1" data-date="20230905">
        <div class="magnet-name"><a href="magnet:?xt=urn:btih:...&amp;dn=...">
          <span class="name">IPX-580-U.torrent.无码破解</span>
          <div class="tags"><span class="tag ...">高清</span></div>
      ★ 容器 class 是 "item odd" / "item "（带尾空格），精确匹配 'class="item"' 会得 0 条。
      ★ data-size 单位是 **MB** 不是字节。
      ★ 站点**不提供做种数** ⇒ seeders 给 null，交给自动检测实测。
   ★ 实测产量：同一番号返回 12~50 条（4K / 无码破解 / 不同字幕组），
      这是别的源给不了的（其它源通常只有 1~3 条）。
   ★ Cloudflare：境内直连恒被拦（裸 curl 403），实测经代理后**不要求 cf_clearance cookie**
      （手机/桌面 UA、甚至空 UA 都能 200），所以这里不需要内置 cookie。
      被判定时返回「需要代理」而不是静默 0 条。
   ============================================================ */

/* ★ 从关键词里抽番号。必须做「前界」校验：
     旧写法 /([A-Z]{2,6})[-_ ]?(\d{2,5})/ 会把 "BANISHED 001" 切成 "NISHED-001"、
     "Jackpot Sisters 001" 切成 "ISTERS-001" —— 实测这种假番号还探测出 42 个做种，
     看着很健康，其实是漫画种子。这里用「前一个字符不能是字母」代替 lookbehind（保持 ES5）。 */
function javdbExtractCode(kw) {
  var s = String(kw || '');
  var exact = s.match(/^\s*([A-Za-z]{2,6})[-_ ]?(\d{3,5})\s*$/);
  if (exact) return exact[1].toUpperCase() + '-' + exact[2];
  var re = /([A-Za-z]{2,6})[-_ ]?(\d{3,5})/g, m;
  while ((m = re.exec(s))) {
    var prev = m.index > 0 ? s.charAt(m.index - 1) : '';
    if (/[A-Za-z]/.test(prev)) continue;      // 被切断的英文单词，不是番号
    return m[1].toUpperCase() + '-' + m[2];
  }
  return '';
}

/* 搜索页 → 只保留「标题开头就是该番号」的详情页链接（相关推荐/热门噪音一律不要） */
function parseJavdbList(body, code) {
  var out = [], seen = {};
  var parts = String(body).split('<div class="item"').slice(1);
  for (var i = 0; i < parts.length; i++) {
    var b = parts[i];
    var h = b.match(/href="(\/v\/[^"?]+)/);
    if (!h) continue;
    var t = txt((b.match(/class="video-title[^"]*"[^>]*>([\s\S]*?)<\/div>/) || [, ''])[1]);
    var head = (t.match(/^[A-Za-z]{2,6}[-_ ]?\d{3,5}/) || [''])[0]
      .replace(/[-_ ]?(\d+)$/, '-$1').toUpperCase();
    if (head !== code || seen[h[1]]) continue;
    seen[h[1]] = 1;
    out.push(h[1]);
  }
  return out;
}

function parseJavdbMagnets(body, code) {
  var out = [], seen = {};
  // ★ (?:odd|even)? 让 "item odd" 和 "item "（尾空格）都能切开
  var parts = String(body).split(/<div class="item (?:odd|even)?"/).slice(1);
  for (var i = 0; i < parts.length; i++) {
    var b = parts[i];
    var a = b.match(/class="magnet-name"[\s\S]*?href="(magnet:[^"]+)"/);
    if (!a) continue;
    var hash = hashFromMagnet(a[1].replace(/&amp;/g, '&'));
    if (!hash || seen[hash]) continue;
    seen[hash] = 1;
    var name = txt((b.match(/<span class="name">([\s\S]*?)<\/span>/) || [, ''])[1]);
    var date = txt((b.match(/<span class="time">([\s\S]*?)<\/span>/) || [, ''])[1]);
    var mb = Number((b.match(/data-size="(\d+)"/) || [, '0'])[1]) || 0;
    var tags = [], tr, tm;
    tr = /<span class="tag[^"]*">([\s\S]*?)<\/span>/g;
    while ((tm = tr.exec(b))) { var tg = txt(tm[1]); if (tg) tags.push(tg); }
    var title = name || (code + ' 磁力');
    out.push({
      // ★ 必须走 buildMagnet：站点原链只有 &dn=、**一个 tracker 都不带**，
      //   这种链做种探测能过但只能靠 DHT 裸跑，下载极慢（电脑版 mx 实测踩过）。
      title: tags.length ? title + ' [' + tags.join('·') + ']' : title,
      magnet: buildMagnet(hash, title),
      size: mb * 1024 * 1024,
      sizeText: mb ? humanSize(mb * 1024 * 1024) : '-',
      seeders: null, leechers: null,
      time: date ? (Date.parse(date.replace(/-/g, '/')) || null) : null,
      source: 'javdb', sourceLabel: 'JavDB',
      detail: ''
    });
  }
  return out;
}

/* ★ 宽限判定抽成**纯函数**，否则这三条判据没法单测（闭包里的 list/done/t0All 都要造）。
   三条缺一不可：
     ① 关键词得是番号 —— 否则为无关搜索白白多等，把 v7.39 提速的 8~10 秒又还回去
     ② javdb 得在本次源清单里 —— 否则等一个根本不会来的源（用户把它关了就永久等）
     ③ 得在宽限期内 —— 否则 javdb 挂了整次搜索收不了尾（本项目反复在防的「不收尾」） */
function javdbPending(kw, listedIds, doneIds, elapsedMs, graceMs) {
  if (!javdbExtractCode(kw)) return false;
  var listed = false;
  for (var i = 0; i < (listedIds || []).length; i++) if (listedIds[i] === 'javdb') listed = true;
  if (!listed) return false;
  for (var q = 0; q < (doneIds || []).length; q++) if (doneIds[q] === 'javdb') return false;
  return elapsedMs < graceMs;
}

/* ---------------- 源清单 ---------------- */
/* v7.37：源清单改为配置驱动（data/magnet-sources.js）。
   ★ 兜底：配置文件没加载进来（被删/拼错）时，必须回落到内置清单 ——
     否则一条源都搜不到，而用户只会看到「全部源都失败了」，很难联想到是配置文件的问题。
   ★ 只取配置里认识的 id 且**顺序与字段以配置为准**：
     配置可以改 label / home / needProxy / enabled，但不能凭空变出新源
     （没有对应解析器的 id 会被忽略，并在启动时静默跳过，不报错打断用户）。 */
var BUILTIN_SOURCES = [
  { id: 'apibay',    label: 'TPB',       lang: 'en', needProxy: false, home: 'https://apibay.org',            base: 'https://apibay.org' },
  { id: 'dmhy',      label: '动漫花园',  lang: 'zh', needProxy: true,  home: 'https://share.dmhy.org',         base: 'https://share.dmhy.org' },
  { id: 'mikan',     label: '蜜柑计划',  lang: 'zh', needProxy: true,  home: 'https://mikanani.me',            base: 'https://mikanani.me' },
  { id: 'btbtla',    label: 'BT影视',    lang: 'zh', needProxy: false, home: 'https://www.btbtla.com',         base: 'https://www.btbtla.com' },
  { id: 'zhongziso', label: '种子搜',    lang: 'zh', needProxy: true,  home: 'https://zhongziso.com',          base: 'https://zhongziso.com' },
  { id: 'zzb',       label: '种子吧',    lang: 'zh', needProxy: false, home: 'https://zzb10.vip',              base: 'https://zzb10.vip' },
  { id: 'sobt',      label: 'Sobt',      lang: 'zh', needProxy: false, home: 'https://sobt11.vip',             base: 'https://sobt11.vip' },
  { id: 'zhaocili',  label: '找磁力',    lang: 'zh', needProxy: false, home: 'https://www.1000zhaocili.xyz',   base: 'https://www.1000zhaocili.xyz', enabled: false },
  { id: 'btfox',     label: '磁力蜘蛛',  lang: 'zh', needProxy: false, home: 'https://btfox11.top',            base: 'https://btfox11.top' },
  { id: 'omagnet',   label: 'ØMagnet',   lang: 'en', needProxy: false, home: 'https://0mag.me',                base: 'https://0mag.me' },
  { id: 'clb',       label: '磁力吧',    lang: 'zh', needProxy: true,  home: 'https://clb13.vip',              base: 'https://clb13.vip' },
  { id: 'dabaicai',  label: '大白菜',    lang: 'zh', needProxy: false, home: 'https://tks.aneurooi20260727.top', base: 'https://tks.aneurooi20260727.top' },
  { id: 'knaben',    label: 'Knaben',    lang: 'en', needProxy: false, home: 'https://knaben.org',             base: 'https://knaben.org' },
  { id: 'nyaa',      label: 'Nyaa',      lang: 'en', needProxy: true,  home: 'https://nyaa.si',                base: 'https://nyaa.si' },
  { id: 'bt4g',      label: 'BT4G',      lang: 'zh', needProxy: true,  home: 'https://bt4gprx.com',            base: 'https://bt4gprx.com' },
  { id: 'animetosho',label: 'AniToSho',  lang: 'en', needProxy: false, home: 'https://animetosho.org',         base: 'https://animetosho.org' },
  { id: 'eztv',      label: 'EZTV',      lang: 'en', needProxy: false, home: 'https://eztvx.to',               base: 'https://eztvx.to' },
  { id: 'javdb',     label: 'JavDB',     lang: 'zh', needProxy: true,  home: 'https://javdb.com',                base: 'https://javdb.com' },
  { id: 'torrentscsv', label: 'Torrents-CSV', lang: 'zh', needProxy: false, home: 'https://torrents-csv.com', base: 'https://torrents-csv.com' },
  { id: 'bitsearch', label: 'BitSearch', lang: 'zh', needProxy: false, home: 'https://bitsearch.eu', base: 'https://bitsearch.eu' }
];

/* 代码里真正有解析器、能被分派的 id（配置写了别的 id 一律忽略） */
var KNOWN_IDS = (function () {
  var m = {}, a = BUILTIN_SOURCES;
  for (var i = 0; i < a.length; i++) m[a[i].id] = 1;
  return m;
})();

/* 把配置项合并到内置项上：内置项提供 base/解析器关联，配置只覆盖用户可改字段。
   ★ 不能让配置**替换**整条（会丢掉 base 与解析器绑定），必须 merge。 */
function buildSources() {
  var cfg = (typeof window !== 'undefined' && window.MAG_SOURCES) || null;
  var out = [];
  var byId = {};
  if (cfg && cfg.length) {
    for (var i = 0; i < cfg.length; i++) {
      var c = cfg[i];
      if (!c || !c.id || !KNOWN_IDS[c.id]) continue;      // 未知 id 静默跳过
      byId[c.id] = c;
    }
  }
  for (var k = 0; k < BUILTIN_SOURCES.length; k++) {
    var b = BUILTIN_SOURCES[k];
    var o = { id: b.id, label: b.label, lang: b.lang, needProxy: b.needProxy, home: b.home, base: b.base };
    if (b.enabled === false) o.enabled = false;
    var c2 = byId[b.id];
    if (c2) {
      if (c2.label) o.label = String(c2.label);
      if (c2.home) o.home = String(c2.home);
      if (c2.base) o.base = String(c2.base);
      if (typeof c2.needProxy === 'boolean') o.needProxy = c2.needProxy;
      if (typeof c2.enabled === 'boolean') o.enabled = c2.enabled;
    }
    out.push(o);
  }
  return out;
}
var SOURCES = buildSources();
/* ==== 大肥猪 APK 版：只保留在本网络实测可直连的源 ==== */
var DFZ_KEEP = { apibay:1, btbtla:1, zzb:1, sobt:1, btfox:1, omagnet:1, dabaicai:1, animetosho:1, eztv:1, torrentscsv:1 };
SOURCES = SOURCES.filter(function (s) { return !!DFZ_KEEP[s.id]; });
var SOURCE_MAP = {};
for (var si = 0; si < SOURCES.length; si++) SOURCE_MAP[SOURCES[si].id] = SOURCES[si];
/* 参与搜索的源（enabled:false 的只保留条目，不发请求） */
function activeSources() {
  var out = [];
  for (var i = 0; i < SOURCES.length; i++) if (SOURCES[i].enabled !== false) out.push(SOURCES[i]);
  return out;
}

/* ---------------- 并发池 ---------------- */
function pool(items, limit, worker) {
  var out = new Array(items.length);
  var i = 0;
  var runners = [];
  var n = Math.min(limit, items.length);
  function run() {
    if (i >= items.length) return Promise.resolve();
    var idx = i++;
    return Promise.resolve()
      .then(function () { return worker(items[idx], idx); })
      .then(function (v) { out[idx] = v; }, function (e) { out[idx] = { __error: e && e.message ? e.message : String(e) }; })
      .then(run);
  }
  for (var k = 0; k < n; k++) runners.push(run());
  return Promise.all(runners).then(function () { return out; });
}
/* Promise.allSettled 的 ES5 等价物（老 WebView 没有 allSettled） */
function settleAll(promises) {
  return Promise.all(promises.map(function (p) {
    return Promise.resolve(p).then(
      function (v) { return { ok: true, v: v }; },
      function (e) { return { ok: false, e: e }; }
    );
  }));
}

/* ============================================================
   ★ 硬截止：给整条源链套一个「到点就断」的外壳（v7.38）
   ============================================================
   为什么必须加：原来 budgetMs（25000）只是在「发起下一个请求前」用
   timedOut(deadline) 检查一次。已经发出去的请求不受它约束 ——
   pool(list, 6, ...) 一次并发 6 个详情页请求，每个都要等原生 HTTP
   默认的 10s connect + 20s read（最坏 30s+），于是「25 秒预算」实测跑到
   34.6 秒（sobt/zzb），用户白等 10 秒只为一个源。

   ★ 关键设计：超时后必须 resolve（不是 reject）。
     reject 会被上层当成「该源失败」，而我们要的是「尽力交付已经拿到的」。
     所以 reject 也转成 {}，让调用方按「0 条」处理，不报错、不污染错误文案。
   ============================================================ */
function capWait(p, ms, fallback) {
  return new Promise(function (resolve, reject) {
    var done = false;
    var timer = setTimeout(function () {
      if (done) return;
      done = true;
      /* 打上标记：上层据此把这条源标成「太慢跳过」而不是「没有结果」。
         两者对用户的意义完全不同 —— 前者可以稍后重搜，后者只能换关键词。
         数组也能挂属性（JS 里数组是对象），这里要的就是给空数组打标记。 */
      if (fallback && typeof fallback === 'object') fallback.__timeout = true;
      resolve(fallback);
    }, Math.max(0, ms));
    Promise.resolve(p).then(function (v) {
      if (done) return;
      done = true; clearTimeout(timer); resolve(v);
    }, function (e) {
      if (done) return;
      done = true; clearTimeout(timer);
      /* ★ 真实失败必须原样往上抛，不能吞成空数组。
         否则「源报错了」会被伪装成「该源 0 条」—— 用户看到「全部源都失败了」时
         永远不知道是哪几个源真的炸了（本项目 magnet.test.mjs 的负向臂专门锁这条）。
         只有「超时」才用 fallback 兜底，因为那是我们主动放弃、不是源的错。 */
      reject(e);
    });
  });
}

/* ============================================================
   网络层
   fetcher(url, opts) -> Promise<{status, body}>
     opts 可以是字符串（= charset，兼容旧调用）或对象：
       { charset, method, body, headers }
   ★ 必须支持 POST + 自定义头：磁力蜘蛛 / ØMagnet 是「POST 根路径 → 302 落地页」，
     大白菜要带 Cookie 才不限流。只给 GET 的实现会让这三个源恒 0 条。
   ============================================================ */
function normOpts(o) {
  if (o == null) return { charset: 'utf-8' };
  if (typeof o === 'string') return { charset: o };
  var r = { charset: o.charset || 'utf-8' };
  if (o.method) r.method = o.method;
  if (o.body != null) r.body = o.body;
  if (o.headers) r.headers = o.headers;
  return r;
}
function getText(fetcher, url, opts) {
  return fetcher(url, normOpts(opts)).then(function (r) {
    if (!r || r.status !== 200) throw new Error('HTTP ' + ((r && r.status) || 0));
    return r.body || '';
  });
}
/* POST 表单 → 跟随 302（原生 HttpURLConnection / 浏览器都会自己跟）。
   万一某层没跟跳转（拿到 3xx 空 body），JS 侧再补一次 GET —— 站点的落地页在 Location 里。 */
function postForm(fetcher, url, form, opts) {
  var o = normOpts(opts);
  o.method = 'POST';
  o.body = form;
  o.headers = { 'Content-Type': 'application/x-www-form-urlencoded' };
  return fetcher(url, o).then(function (r) {
    if (r && r.status === 200) return r.body || '';
    throw new Error('HTTP ' + ((r && r.status) || 0));
  });
}
function timedOut(deadline) { return deadline && Date.now() > deadline; }

/* ============================================================
   单源执行
   ============================================================ */
function runSource(s, kw, fetcher, deadline, opts) {
  var timeoutHint = (opts && opts.perSourceTimeout) || 20000;

  if (s.id === 'apibay') {
    return getText(fetcher, (s.base || 'https://apibay.org') + '/q.php?q=' + enc(kw) + '&cat=0')
      .then(function (b) {
        var items = parseApibay(b, kw);
        // apibay 对多词短语常返回 0 条，对单词命中率高 ⇒ 退化到最长词再客户端过滤
        if (!items.length && /\s/.test(kw)) {
          var longest = kw.split(/\s+/).sort(function (a, b) { return b.length - a.length; })[0];
          return getText(fetcher, (s.base || 'https://apibay.org') + '/q.php?q=' + enc(longest) + '&cat=0')
            .then(function (b2) { return parseApibay(b2, kw); });
        }
        return items;
      });
  }
  if (s.id === 'dmhy') {
    return getText(fetcher, (s.base || 'https://share.dmhy.org') + '/topics/list?keyword=' + enc(kw))
      .then(function (b) { return parseDmhy(b, kw); });
  }
  if (s.id === 'zhongziso') {
    return getText(fetcher, (s.base || 'https://zhongziso.com') + '/list/' + enc(kw) + '/1')
      .then(function (b) { return parseZhongziso(b, kw); });
  }
  if (s.id === 'mikan') {
    return getText(fetcher, (s.base || 'https://mikanani.me') + '/RSS/Search?searchstr=' + enc(kw)).then(function (b) {
      var list = parseMikanList(b, kw).slice(0, 10);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, it.detail).then(function (h) { return parseMikanDetail(h, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'btbtla') {
    var base = s.base || 'https://www.btbtla.com';
    return getText(fetcher, base + '/search/' + enc(kw)).then(function (b) {
      var hits = parseBtbtlaList(b, kw);
      return pool(hits, 3, function (h) {
        if (timedOut(deadline)) return [];
        return getText(fetcher, base + '/detail/' + h.id + '.html').then(function (d) {
          var ids = parseBtbtlaDetail(d);
          return pool(ids, 6, function (t) {
            return getText(fetcher, base + '/tdown/' + t + '.html').then(function (p) {
              var info = parseBtbtlaTdown(p);
              if (!info) return null;
              return {
                title: info.name || h.title,
                magnet: buildMagnet(info.hash, info.name || h.title),
                size: 0, sizeText: '-', seeders: null, leechers: null, time: null,
                cat: '影视',
                source: 'btbtla', sourceLabel: 'BT影视',
                detail: base + '/tdown/' + t + '.html'
              };
            }, function () { return null; });
          }).then(function (arr) { return arr.filter(Boolean); });
        }, function () { return []; });
      }).then(function (arr) {
        var flat = [];
        for (var i = 0; i < arr.length; i++) if (Array.isArray(arr[i])) flat = flat.concat(arr[i]);
        return flat;
      });
    });
  }
  if (s.id === 'zzb') {
    return getText(fetcher, (s.base || 'https://zzb10.vip') + '/search?wd=' + enc(b64(kw))).then(function (b) {
      var list = parseZzbList(b, kw);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, (s.base || 'https://zzb10.vip') + '/seed/' + it.id).then(function (d) { return parseZzbDetail(d, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'sobt') {
    return getText(fetcher, (s.base || 'https://sobt11.vip') + '/q/' + enc(b64(kw).replace(/=+$/, ''))).then(function (b) {
      var list = parseSobtList(b, kw);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, (s.base || 'https://sobt11.vip') + '/doc/' + it.id + '.html').then(function (d) { return parseSobtDetail(d, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'zhaocili') {
    var zbase = zhaociliBase();
    return getText(fetcher, zbase + '/search/' + enc(kw) + '.html').then(function (b) {
      var list = parseZhaociliList(b, kw);
      return pool(list, 5, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, zbase + '/detail/' + it.id + '.html')
          .then(function (d) { return parseZhaociliDetail(d, it, zbase); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'btfox') {
    // ★ 这一站要原始关键词（base64 → 200 但 0 结果）
    return postForm(fetcher, (s.base || 'https://btfox11.top') + '/', 'wd=' + enc(kw)).then(function (body) {
      var list = parseBtfoxList(body, kw);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, (s.base || 'https://btfox11.top') + '/info/' + it.id)
          .then(function (d) { return parseBtfoxDetail(d, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'omagnet') {
    return postForm(fetcher, (s.base || 'https://0mag.me') + '/', 'q=' + enc(kw)).then(function (body) {
      var list = parseOmagnetList(body, kw);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, (s.base || 'https://0mag.me') + '/!' + it.id)
          .then(function (d) { return parseOmagnetDetail(d, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'clb') {
    return getText(fetcher, (s.base || 'https://clb13.vip') + '/s/' + enc(b64url(kw))).then(function (body) {
      var list = parseClbList(body, kw);
      return pool(list, 6, function (it) {
        if (timedOut(deadline)) return null;
        return getText(fetcher, (s.base || 'https://clb13.vip') + '/detail/' + it.id)
          .then(function (d) { return parseClbDetail(d, it); }, function () { return null; });
      }).then(function (arr) { return arr.filter(Boolean); });
    });
  }
  if (s.id === 'dabaicai') {
    var q = rc4Hex(kw);
    var lastErr = null;
    function tryHost(idx) {
      if (idx >= DABAICAI_HOSTS.length) return Promise.reject(lastErr || new Error('大白菜所有域名都没响应'));
      var host = DABAICAI_HOSTS[idx];
      var url = host + '/book3.php?q=' + q + '&m=&f=_all&s=&p=-1';
      return getText(fetcher, url, { headers: { cookie: DABAICAI_COOKIE } }).then(function (body) {
        var rows = parseDabaicai(body, kw);
        if (!rows.length) { lastErr = new Error('大白菜没结果'); return tryHost(idx + 1); }
        return rows.map(function (it) {
          return {
            title: it.title, magnet: buildMagnet(it.hash, it.title),
            size: null, sizeText: '-',            // ★ 该接口不返回体积
            seeders: null, leechers: null, time: null,
            source: 'dabaicai', sourceLabel: '大白菜',
            detail: host + '/book3.php?q=' + q + '&m=&f=_all&s=&p=1'
          };
        });
      }, function (e) { lastErr = e; return tryHost(idx + 1); });
    }
    return tryHost(0);
  }
  if (s.id === 'knaben') {
    /* ★★★ v7.39 真机实测后改：10 个分类一次性并发 = 10 条线程被它独占。
       同一台 MIX 2S 上，knaben 的耗时在 2.6s 到 26s 之间剧烈波动
       （ubuntu 2.6s / movie 12s / 另两轮 26s），因为它打 10 个分类请求，
       每个都可能撞上慢响应；一慢就同时占住 10 条原生线程，把其它源全堵住。
       实测「ubuntu」预算 18s 那轮 knaben 2.6s 回来 → 6.9s 拿满 150 条；
       预算 25s 那轮 knaben 26s → 结果反而只有 55 条。
       ⇒ 改成**分级取用**：先只打 4 个主力分类（电影/剧集/音乐无损/电子书），
         拿到足够结果就不再打剩下 6 个。既保住覆盖，又不再独占线程。 */
    var qk = enc(kw);
    var FIRST_WAVE = [0, 2, 4, 6];        /* KNABEN_CATS 下标：电影/剧集/音乐无损/电子书 */
    var ENOUGH = 30;                      /* 第一波就拿到这么多，后面不再打 */
    function fetchCat(c) {
      return getText(fetcher, (s.base || 'https://knaben.org') + '/search/' + qk + '/' + c.id + '/1/seeders')
        .then(function (b) {
          var rows = parseKnaben(b);
          for (var i = 0; i < rows.length; i++) if (!rows[i].cat) rows[i].cat = c.name;
          return rows;
        }, function () { return []; });
    }
    var wave1 = FIRST_WAVE.map(function (ci) { return fetchCat(KNABEN_CATS[ci]); });
    var jobs = wave1;
    return settleAll(wave1).then(function (b1) {
      var got = 0;
      for (var q = 0; q < b1.length; q++) got += b1[q].ok ? (b1[q].v || []).length : 0;
      /* 第一波够用 ⇒ 剩下 6 个分类直接不打（省 6 条线程 + 6 次可能的长等待） */
      if (got >= ENOUGH) return b1;
      var rest = KNABEN_CATS.map(function (c, i) { return i; })
        .filter(function (i) { return FIRST_WAVE.indexOf(i) < 0; })
        .map(function (ci) { return fetchCat(KNABEN_CATS[ci]); });
      return settleAll(rest).then(function (b2) { return b1.concat(b2); });
    }).then(function (batches) {
      var seen = {}, items = [];
      for (var bi = 0; bi < batches.length; bi++) {
        var b = batches[bi].ok ? (batches[bi].v || []) : [];
        for (var i = 0; i < b.length; i++) {
          var x = b[i];
          if (seen[x.hash]) continue;
          if (!relevant(x.title, kw)) continue;
          seen[x.hash] = 1;
          items.push({
            hash: x.hash, title: x.title,
            magnet: buildMagnet(x.hash, x.title),
            size: parseSize(x.size),
            sizeText: x.size && /[KMGT]i?B/i.test(x.size) ? x.size : '-',
            seeders: x.seed, leechers: x.leech,
            time: x.date ? (Date.parse(x.date + 'T00:00:00') || null) : null,
            cat: x.cat || '',
            source: 'knaben', sourceLabel: 'Knaben',
            detail: (s.base || 'https://knaben.org') + '/search/' + qk + '/0/1/seeders'
          });
        }
      }
      return items;
    });
  }
  if (s.id === 'nyaa') {
    var qn = enc(kw);
    var njobs = NYAA_CATS.map(function (cat) {
      return getText(fetcher, (s.base || 'https://nyaa.si') + '/?f=0&c=' + cat.c + '&q=' + qn)
        .then(function (b) { return parseNyaa(b, kw, cat.name); }, function () { return []; });
    });
    return settleAll(njobs).then(function (batches) {
      var seen = {}, items = [];
      for (var bi2 = 0; bi2 < batches.length; bi2++) {
        var b2 = batches[bi2].ok ? (batches[bi2].v || []) : [];
        for (var j = 0; j < b2.length; j++) {
          var y = b2[j];
          if (seen[y.hash]) continue;
          seen[y.hash] = 1;
          items.push({
            hash: y.hash, title: y.title,
            magnet: buildMagnet(y.hash, y.title),
            size: parseSize(y.size),
            sizeText: y.size || '-',
            seeders: y.seed, leechers: y.leech, time: null,
            cat: y.catName || '',
            source: 'nyaa', sourceLabel: 'Nyaa',
            detail: (s.base || 'https://nyaa.si') + '/?f=0&c=0_0&q=' + qn
          });
        }
      }
      return items;
    });
  }
  if (s.id === 'bt4g') {
    return getText(fetcher, (s.base || 'https://bt4gprx.com') + '/search?q=' + enc(kw) + '&page=rss')
      .then(function (b) { return parseBt4g(b, kw); });
  }
  if (s.id === 'animetosho') {
    return getText(fetcher, (s.base || 'https://animetosho.org') + '/search?q=' + enc(kw))
      .then(function (b) { return parseAnimetosho(b, kw); });
  }
  if (s.id === 'eztv') {
    return getText(fetcher, (s.base || 'https://eztvx.to') + '/api/get-torrents?limit=100')
      .then(function (b) { return parseEztv(b, kw); });
  }
  if (s.id === 'javdb') {
    var jcode = javdbExtractCode(kw);
    if (!jcode) return Promise.resolve([]);      // ★ 识别不到番号 ⇒ 一个请求都不发
    var jbase = s.base || 'https://javdb.com';
    var CF_RE = /Just a moment|cf-browser-verification|Attention Required/i;
    return getText(fetcher, jbase + '/search?q=' + enc(jcode) + '&f=all').then(function (b) {
      if (CF_RE.test(b.slice(0, 4000))) throw new Error('需要代理（被 Cloudflare 拦）');
      var hrefs = parseJavdbList(b, jcode);
      if (!hrefs.length) return [];
      if (timedOut(deadline)) return [];
      return getText(fetcher, jbase + hrefs[0]).then(function (d) {
        if (CF_RE.test(d.slice(0, 4000))) throw new Error('需要代理（详情页被拦）');
        return parseJavdbMagnets(d, jcode);
      });
    });
  }
  if (s.id === 'torrentscsv') {
    return getText(fetcher, 'https://torrents-csv.com/service/search?q=' + enc(kw) + '&size=100')
      .then(function (b) {
        var d;
        try { d = JSON.parse(b); } catch (e) { return []; }
        var list = (d && Array.isArray(d.torrents)) ? d.torrents : [];
        var seen = {}, items = [];
        for (var i = 0; i < list.length; i++) {
          var t = list[i] || {};
          var h = normalizeHash(t.infohash);
          if (!h || seen[h]) continue;
          seen[h] = 1;
          var name = String(t.name || '').trim();
          if (!name || !relevant(name, kw)) continue;
          var size = Number(t.size_bytes) || 0;
          var sd = Number(t.seeders), lc = Number(t.leechers);
          items.push({
            hash: h, title: decodeEnt(name),
            magnet: buildMagnet(h, name),
            size: size, sizeText: size ? humanSize(size) : '-',
            seeders: isFinite(sd) && sd >= 0 && sd < 1e9 ? sd : null,
            leechers: isFinite(lc) && lc >= 0 && lc < 1e9 ? lc : null,
            time: t.created_unix ? Number(t.created_unix) * 1000 : null,
            source: 'torrentscsv', sourceLabel: 'Torrents-CSV', detail: 'https://torrents-csv.com/'
          });
        }
        return items;
      });
  }
  if (s.id === 'bitsearch') {
    var bh = ['bitsearch.eu', 'solidtorrents.eu'];
    function tryBit(i) {
      if (i >= bh.length) return Promise.resolve([]);
      return getText(fetcher, 'https://' + bh[i] + '/api/v1/search?q=' + enc(kw) + '&category=all&page=1&sort=seeders')
        .then(function (b) {
          var d;
          try { d = JSON.parse(b); } catch (e) { return tryBit(i + 1); }
          if (!d || d.success === false || !Array.isArray(d.results)) return tryBit(i + 1);
          var seen = {}, items = [];
          for (var j = 0; j < d.results.length; j++) {
            var t = d.results[j] || {};
            var h = normalizeHash(t.infohash);
            if (!h || seen[h]) continue;
            seen[h] = 1;
            var name = String(t.title || '').trim();
            if (!name || !relevant(name, kw)) continue;
            var size = Number(t.size) || 0;
            var sd = Number(t.seeders), lc = Number(t.leechers);
            items.push({
              hash: h, title: decodeEnt(name),
              magnet: buildMagnet(h, name),
              size: size, sizeText: size ? humanSize(size) : '-',
              seeders: isFinite(sd) && sd >= 0 && sd < 1e9 ? sd : null,
              leechers: isFinite(lc) && lc >= 0 && lc < 1e9 ? lc : null,
              time: t.updatedAt ? (Date.parse(t.updatedAt) || null) : null,
              cat: Number(t.category) === 3 ? '影视' : Number(t.category) === 2 ? '电影' : '',
              source: 'bitsearch', sourceLabel: 'BitSearch', detail: 'https://bitsearch.eu/'
            });
          }
          return items;
        }, function () { return tryBit(i + 1); });
    }
    return tryBit(0);
  }
  return Promise.reject(new Error('未知源 ' + s.id));
}

/* ============================================================
   聚合搜索
   fetcher(url, opts) -> Promise<{status:Number, body:String}>
   ============================================================ */
/* 合并后最多显示多少条（finalize 截断 + searchAll「够数即停」共用）
   ★ 必须是同一份常量：两处各写 150 时，改一处另一处不会跟着改，会静默不一致。 */
var MAG_TOTAL_CAP = 150;
/* 整体搜索预算（毫秒）。真机 A/B 得出，见 searchAll 里的对打数据。 */
var MAG_BUDGET_MS = 18000;

function searchAll(kw, opts) {
  opts = opts || {};
  var fetcher = opts.fetcher;
  var only = opts.sources || null;
  /* ★ v7.39 真机 A/B 定的 18000（原来 25000）。
     同一台 MIX 2S 上同关键词对打：
       预算 25s → ubuntu 26.3s/55 条、movie 27.1s/150 条
       预算 18s → ubuntu  6.9s/150 条、movie 16.0s/150 条
       预算 12s → ubuntu 13.9s/53 条、movie 14.0/60 条   ← 开始丢结果
     ⇒ 18s 与 25s 结果持平甚至更好，却少等 8~10 秒；12s 会砍掉 knaben 的有效结果。
     配合 capWait 的 +1500ms 收尾余量，实际最迟约 19.5 秒一定结束。 */
  var budgetMs = opts.budgetMs || MAG_BUDGET_MS;
  var perSourceTimeout = opts.perSourceTimeout || 20000;
  var t0All = Date.now();
  var deadline = t0All + budgetMs;
  if (!fetcher) return Promise.reject(new Error('缺少 fetcher'));

  var list = activeSources().filter(function (s) { return !only || only.indexOf(s.id) >= 0; });
  var onPartial = opts.onPartial || null;
  /* v7.36：先到先显示。
     ★ 为什么需要：17 个源快慢差 20 倍（apibay 1.7s，btfox/omagnet 30s+）。
       全部 Promise.all 等到最慢的才出结果 ⇒ 用户第一秒就有 100 条可选，
       却要干等 30 秒看着空白页。实测「ubuntu」总耗时 31.6s、前 25s 界面全空。
     ★ 只做「渲染提前」，不改最终结果：每源回来就把已完成的结果重跑一次 finalize，
       最终仍以 Promise.all 那次为准（含兜底重查），所以排序/去重/截断与原来完全一致。 */
  var done = [];
  /* ★ v7.39「够数即停」：显示上限是 150 条（finalize 的 TOTAL_CAP）。
     实测累积曲线：第 11 秒就已经凑满 150 条，之后 11→21 秒新增 **0 条** ——
     多等的 10 秒纯属白等（用户看不到任何新内容）。
     所以一旦去重后够 150 条，立刻收工，不等剩下的慢源。 */
  var TOTAL_CAP = MAG_TOTAL_CAP;   /* ★ 与 finalize 共用，改一处即可 */
  var settledEarly = false;
  var wakeEarly = null;
  var earlyDone = new Promise(function (res) { wakeEarly = res; });
  function finishEarly() {
    if (settledEarly) return;
    settledEarly = true;
    try { wakeEarly(); } catch (e) {}
  }
  /* ★ 是否已经「够数」——必须问**真正的 finalize**，不能自己再数一遍。
     我第一版就是自己写了个去重计数，漏掉了 finalize 的「每源最多 60 条」截断：
     apibay 单源含退路重查能吐 ~200 条 ⇒ 单源就凑满 150 ⇒ 误判提前收工，
     而 finalize 又把超出 60 的部分丢掉 ⇒ 用户只拿到 60 条就结束了。
     ★ 这是本项目第 4 次「测试/判据自己抄了一份实现」，教训：
       凡是「判断某算法产出够不够」，就调用那个算法本身，不要复刻它的规则。 */
  function enoughNow() {
    var ordered = snapshotResults();
    var fin = finalize(kw, ordered);
    return fin.count >= TOTAL_CAP;
  }

  /* 番号查询 + javdb 在清单里但还没回 + 仍在宽限期内 ⇒ 暂缓提前收工。
     ★ 三条都必要：少第一条会为无关搜索白白多等，少第二条会等一个根本不会来的源，
       少第三条就变成「javdb 挂了整次搜索收不了尾」。 */
  var JAVDB_GRACE_MS = 13000;   /* 总预算 18s，留 5s 给收尾与重查 */
  function pendingHighValue() {
    var listedIds = [], doneIds = [];
    for (var i = 0; i < list.length; i++) listedIds.push(list[i].id);
    for (var q = 0; q < done.length; q++) doneIds.push(done[q].source);
    return javdbPending(kw, listedIds, doneIds, Date.now() - t0All, JAVDB_GRACE_MS);
  }

  var tasks = list.map(function (s) {
    var t0 = Date.now();
    var p;
    try { p = runSource(s, kw, fetcher, deadline, { perSourceTimeout: perSourceTimeout }); }
    catch (e) { p = Promise.reject(e); }
    /* ★ 硬截止：预算到点就返回「空结果」，不再等已经发出去的慢请求。
       fallback 用 [] 而不是抛错 —— 超时的源按「0 条」处理，不计入失败。 */
    var remain = deadline - Date.now() + 1500;   /* 留 1.5s 给最后一批正常收尾 */
    p = capWait(p, remain > 0 ? remain : 0, []);
    return p.then(function (items) {
      var cut = Array.isArray(items) && items.__timeout;
      if (cut) items = [];
      return { source: s.id, label: s.label, ok: true, ms: Date.now() - t0,
               n: items.length, items: items, cut: !!cut };
    }, function (e) {
      /* ★ 被「搜索已结束」掐掉的源不算失败 —— 是我们主动不等了。
         否则用户会在失败区看到一堆「本次搜索已结束」，以为是源挂了。 */
      var msg = (e && e.message) || '失败';
      if (/本次搜索已结束/.test(msg)) {
        return { source: s.id, label: s.label, ok: true, ms: Date.now() - t0,
                 n: 0, items: [], skipped: true };
      }
      return { source: s.id, label: s.label, ok: false, ms: Date.now() - t0, n: 0, error: msg, items: [] };
    }).then(function (rec) {
      done.push(rec);
      /* 回调里绝不能让异常冒出去 —— 否则整个 Promise.all 被带崩，
         用户不但看不到增量，连最终结果都没了。 */
      if (onPartial) { try { onPartial(done, list.length); } catch (e2) {} }
      /* 够 150 条就收工。放在 onPartial 之后，保证用户先看到这批增量再结束。
         ★ v7.44 例外：搜「番号」时 javdb 要两次请求（列表→详情），是最慢的一档，
           而它恰恰是番号查询里**价值最高**的源（同一番号给 12~50 个版本：
           4K / 无码破解 / 不同字幕组，别的源通常只有 1~3 条）。
           原来别的源先凑满 150 就会把它掐掉 ⇒ 新源形同虚设。
           ⇒ 它没回来之前暂缓收工，但宽限有上限（JAVDB_GRACE_MS），
             到点照常收工 —— **绝不永久等**（这是本项目反复在防的「不收尾」）。 */
      if (!settledEarly && enoughNow() && !pendingHighValue()) finishEarly();
      return rec;
    });
  });

  /* 按「源清单顺序」拼当前快照：提前收工时未回源的用空记录占位，
     并标 skipped（区别于 cut：不是它慢，是我们已经够了）。 */
  function snapshotResults() {
    var out = [];
    for (var i = 0; i < list.length; i++) {
      var found = null;
      for (var q = 0; q < done.length; q++) {
        if (done[q].source === list[i].id) { found = done[q]; break; }
      }
      out.push(found || {
        source: list[i].id, label: list[i].label, ok: true, ms: 0,
        n: 0, items: [], cut: false, skipped: true
      });
    }
    return out;
  }

  var allDone = Promise.all(tasks).then(function (results) {
    finishEarly();                 /* 全回也算结束，别再让 early 挂着 */
    return results;
  });
  var raced = Promise.race([
    allDone,
    earlyDone.then(function () { return snapshotResults(); })
  ]);

  return raced.then(function (results) {
    /* ★ 兜底重查：整串搜不到（站点把多词短语当 AND、或把中文整串忽略）时，
         退到「最有信息量的词」/ 切掉结尾季集版限定词，再按**原关键词**重新评级过滤。
         只对「首轮又快又空」的源做，慢源（BT影视 三级链路 10s+）不重查，否则越等越久。 */
    var RETRY_MAX_MS = 8000;
    var retries = retryQueries(kw).slice(0, 2);
    if (!retries.length) return finalize(kw, results);
    var retryJobs = [];
    for (var i = 0; i < results.length; i++) {
      (function (idx) {
        var r = results[idx];
        /* ★ 三类都不重查：
           · 失败的（r.ok=false）—— 已经报过错，重查大概率还是错
           · 有结果的 —— 不需要
           · 够数即停跳过的（skipped）—— 它压根没跑完，重查等于把 early-stop 撤掉
           · 超时的（cut）—— 同理，它就是慢，再查一次只会再慢一次 */
        if (!r.ok || r.items.length > 0) return;
        if (r.skipped || r.cut) return;
        if (r.ms > RETRY_MAX_MS) return;
        if (deadline - Date.now() < RETRY_MAX_MS) return;
        retryJobs.push((function () {
          var step = 0;
          function next() {
            if (step >= retries.length) return Promise.resolve(null);
            if (Date.now() >= deadline) return Promise.resolve(null);
            if (Date.now() - t0All > RETRY_MAX_MS) return Promise.resolve(null);
            var q = retries[step++];
            var src = SOURCE_MAP[r.source];
            return runSource(src, q, fetcher, deadline, { perSourceTimeout: Math.min(perSourceTimeout, 6000) })
              .then(function (items) {
                var kept = [];
                for (var k = 0; k < items.length; k++) {
                  if (items[k] && items[k].title && relevance(items[k].title, kw).tier > 0) kept.push(items[k]);
                }
                if (!kept.length) return next();
                return { idx: idx, items: kept, refallback: q };
              }, function () { return next(); });
          }
          return next();
        })());
      })(i);
    }
    return Promise.all(retryJobs).then(function (done) {
      for (var d = 0; d < done.length; d++) {
        var it = done[d];
        if (!it) continue;
        var r = results[it.idx];
        results[it.idx] = {
          source: r.source, label: r.label, ok: true, ms: r.ms,
          n: it.items.length, items: it.items, refallback: it.refallback
        };
      }
      return finalize(kw, results);
    });
  });
}

function finalize(kw, results) {
  var seen = {};
  var merged = [];
  /* ★ 单个源最多收 60 条、合并后最多 150 条：
     大白菜的 p=-1 一次能吐 300 条（多页重复），全渲染到手机上会卡 ——
     列表是一张张 card 手写 innerHTML 的，几百张在 MIX 2S 上肉眼可见地掉帧。
     反正用户是「搜到就走」，150 条足够挑。 */
  var PER_SOURCE_CAP = 60;
  var TOTAL_CAP = MAG_TOTAL_CAP;   /* ★ 与 searchAll 的「够数即停」共用同一个常量 */
  for (var r = 0; r < results.length; r++) {
    var its = results[r].items || [];
    var took = 0;
    for (var j = 0; j < its.length; j++) {
      var it = its[j];
      if (!it || !it.magnet) continue;
      var h = hashFromMagnet(it.magnet);
      if (!h || seen[h]) continue;
      seen[h] = 1;
      it.hash = h;
      var rel = relevance(it.title || '', kw);
      it.relTier = rel.tier;
      it.relScore = rel.score;
      if (!it.type) it.type = catType(it.cat, it.title);
      merged.push(it);
      if (++took >= PER_SOURCE_CAP) break;
    }
  }
  /* 排序：完全命中 > 弱相关；同档内做种多优先，其次体积大 */
  merged.sort(function (a, b) {
    var ra = (b.relTier || 0) - (a.relTier || 0);
    if (ra !== 0) return ra;
    var sa = a.seeders == null ? -1 : a.seeders;
    var sb = b.seeders == null ? -1 : b.seeders;
    if (sa !== sb) return sb - sa;
    return (b.size || 0) - (a.size || 0);
  });
  if (merged.length > TOTAL_CAP) merged = merged.slice(0, TOTAL_CAP);
  return {
    keyword: kw, count: merged.length, items: merged,
    sources: results.map(function (x) {
      return { source: x.source, label: x.label, ok: x.ok, ms: x.ms, n: x.n,
               error: x.error || '', refallback: x.refallback || '',
               cut: !!x.cut, skipped: !!x.skipped };
    })
  };
}

/* ============================================================
   死活检测（HTTP tracker announce → bencode 的 complete/incomplete）
   ★ 本机（及手机）UDP/DHT 都不可靠，只能走 HTTP tracker。
   ★ event=stopped：返回同样完整的 swarm 数，且 tracker 立刻忘掉这个假 peer，
     不污染别人的路由表。peer_id 由 infoHash 派生固定，重复检测不累积幽灵节点。
   ★ 分级阈值来自 2026-10-22 的真实对照实验（apibay 标称 51→实测 54 等）。
   ★ unknown（tracker 全无回包）必须与 dead（有人回包但 0 做种）分开 ——
     把「网络没问到」说成「种子死了」是误判。
   ============================================================ */
function pctEncodeBytes(buf) {
  var s = '';
  for (var i = 0; i < buf.length; i++) s += '%' + ('0' + buf[i].toString(16)).slice(-2);
  return s;
}
function hexToBytes(hex) {
  var out = [];
  for (var i = 0; i + 2 <= hex.length; i += 2) out.push(parseInt(hex.substr(i, 2), 16));
  return out;
}
function asciiBytes(str) {
  var out = [];
  for (var i = 0; i < str.length; i++) out.push(str.charCodeAt(i) & 0xff);
  return out;
}
function announceUrl(tracker, hashHex) {
  var hb = hexToBytes(hashHex);
  // peer_id = '-WB0100-' + hash 前 12 位（共 20 字节），固定可复现
  var pid = asciiBytes('-WB0100-' + hashHex.slice(0, 12));
  return tracker.replace(/\/announce$/, '') + '/announce' +
    '?info_hash=' + pctEncodeBytes(hb) +
    '&peer_id=' + pctEncodeBytes(pid) +
    '&port=6881&uploaded=0&downloaded=0&left=1&compact=1&event=stopped&numwant=0';
}
function parseAnnounce(body) {
  var s = String(body || '');
  var c = s.match(/8:completei(\d+)e/);
  var inc = s.match(/10:incompletei(\d+)e/);
  if (!c) {
    var fail = s.match(/14:failure reason(\d+):/);
    if (fail) {
      /* ★ 长度前缀的位数不固定（failure reason 常见 1~3 位）——
         千万别写死 fail.index+19，那只对 1 位长度成立，2 位以上会截歪；
         也别手数 "14:failure reason" 的长度（是 17 不是 18，"14:" 只占 3 字符），
         直接用匹配串自身的长度当起点，位数再多也不会错。 */
      var n = Number(fail[1]);
      var start = fail.index + fail[0].length;
      return { ok: false, error: 'tracker: ' + s.slice(start, start + n).slice(0, 60) };
    }
    return { ok: false, error: '响应无 complete 字段' };
  }
  return { ok: true, seeders: Number(c[1]), leechers: inc ? Number(inc[1]) : 0 };
}
function classifyAlive(seeders, leechers, responders) {
  if (!responders) return { ok: false, level: 'unknown', verdict: '查不到（tracker 全无回包）' };
  if (seeders >= 20) return { ok: true, level: 'healthy', verdict: '健康 · ' + seeders + ' 个做种' };
  if (seeders >= 5) return { ok: true, level: 'ok', verdict: seeders + ' 个做种 · 能下，速度看运气' };
  if (seeders >= 1) return { ok: true, level: 'weak', verdict: '只有 ' + seeders + ' 个做种 · 会很慢' };
  if (leechers > 0) return { ok: false, level: 'leeching', verdict: '没有做种，' + leechers + ' 个吸血中 · 大概率下不动' };
  return { ok: false, level: 'dead', verdict: '死种 · 没人做种' };
}
/**
 * 探测一条磁力的死活（v7.28 重写：可配置 tracker 数 + 硬超时）
 *
 * @param opts.trackers      问几个 tracker（数字）或显式 tracker 数组。默认 3
 * @param opts.deadlineMs    单请求硬超时，默认 6000。到点立即放弃
 *
 * ★ 为什么必须改：
 *   原来固定 7 个 tracker、并发 4、**没有任何超时** —— 完全依赖原生 http 的
 *   connect 10s + read 20s。某些 tracker 会「连上了但不回包」，那就是整整 20 秒
 *   一条；7 个里只要 2 个这样，一条磁力就 40 秒。20 条叠起来就是分钟级。
 *   announce 是 UDP 协议以外的 HTTP GET，正常情况下 1~2 秒必回 —— 6 秒不回就是死了。
 */
function probeAlive(hash, opts) {
  opts = opts || {};
  var fetcher = opts.fetcher;
  var h = normalizeHash(hash);
  if (!h) return Promise.resolve({ hash: null, ok: false, level: 'unknown', verdict: 'infoHash 非法', seeders: 0, leechers: 0, responders: 0 });
  if (!fetcher) return Promise.resolve({ hash: h, ok: false, level: 'unknown', verdict: '缺少网络通道', seeders: 0, leechers: 0, responders: 0 });

  var n = (typeof opts.trackers === 'number') ? opts.trackers
        : (opts.trackers && opts.trackers.length) ? opts.trackers.length : 3;
  var list = (opts.trackers && typeof opts.trackers !== 'number') ? opts.trackers : PROBE_TRACKERS;
  var picked = list.slice(0, Math.max(1, n));
  var deadline = opts.deadlineMs || 6000;

  /* 硬超时包装：原生的 read timeout 是 20s，这里在 JS 层再压一道。
     超时的那个 Promise 给 {__timeout:true} 而不是 reject —— 让 pool 继续往下走，
     不能让一个死 tracker 把整条磁力的检测拖住。 */
  function withDeadline(p) {
    return new Promise(function (res) {
      var settled = false;
      var t = setTimeout(function () {
        if (settled) return;
        settled = true;
        res({ __error: 'timeout' });
      }, deadline);
      p.then(function (v) {
        if (settled) return;
        settled = true;
        clearTimeout(t);
        res(v);
      }, function (e) {
        if (settled) return;
        settled = true;
        clearTimeout(t);
        res({ __error: (e && e.message) || 'error' });
      });
    });
  }

  return pool(picked, picked.length, function (t) {
    return withDeadline(fetcher(announceUrl(t, h), { charset: 'latin1' }).then(function (r) {
      if (!r || r.status !== 200) throw new Error('HTTP ' + ((r && r.status) || 0));
      var p = parseAnnounce(r.body);
      if (!p.ok) throw new Error(p.error);
      return p;
    }, function (e) { return { __error: (e && e.message) || 'error' }; }));
  }).then(function (arr) {
    var good = [];
    for (var i = 0; i < arr.length; i++) if (arr[i] && arr[i].ok) good.push(arr[i]);
    var seeders = 0, leechers = 0;
    for (var k = 0; k < good.length; k++) {
      if (good[k].seeders > seeders) seeders = good[k].seeders;
      if (good[k].leechers > leechers) leechers = good[k].leechers;
    }
    var v = classifyAlive(seeders, leechers, good.length);
    return { hash: h, seeders: seeders, leechers: leechers, responders: good.length, tried: picked.length, level: v.level, ok: v.ok, verdict: v.verdict };
  });
}

/* 存活排序：健康的排前面，死的沉底；同档保留原顺序（稳定排序） */
/**
 * 只把**已测出是死的**沉底，其余保持原顺序（v7.28 新增）。
 *
 * ★ 为什么不能再用 sortByAlive：那个函数给「没测过」rank=5、给「死种」rank=4，
 *   全量检测时没问题（全都测过）。但 v7.28 改成只测前 8 条之后，
 *   后 12 条是"没测过"(5)，而前 8 条里测出的死种是 (4) ——
 *   **死种会排到没测过的前面**，正好反了。
 *
 * 现在的语义：稳定分区 —— 死种挪到末尾，活种和没测过的各自保持原始相对顺序。
 * 用户看到的列表不会莫名大洗牌，死的也确实沉下去了。
 */
function sinkDead(items) {
  var alive = [], dead = [];
  for (var i = 0; i < items.length; i++) {
    var x = items[i];
    var isDead = x.alive && x.alive.ok === false && x.alive.level !== 'unknown';
    if (isDead) dead.push(x); else alive.push(x);
  }
  return alive.concat(dead);
}

function sortByAlive(items) {
  var rank = { healthy: 0, ok: 1, weak: 2, leeching: 3, dead: 4, unknown: 5 };
  return items.map(function (x, i) { return { x: x, i: i }; })
    .sort(function (a, b) {
      var ra = a.x.alive ? (rank[a.x.alive.level] == null ? 5 : rank[a.x.alive.level]) : 5;
      var rb = b.x.alive ? (rank[b.x.alive.level] == null ? 5 : rank[b.x.alive.level]) : 5;
      if (ra !== rb) return ra - rb;
      return a.i - b.i;
    })
    .map(function (o) { return o.x; });
}

/* ============================================================
   直解析：识别磁力链 / infoHash + 从公共缓存站取 .torrent 文件清单
   移植自 magnet-search/lib/smart.mjs classifyInput + lib/torrent.mjs
   （mirror 路径；peer metadata 在 WebView 里跑不了，元数据取不到时
     交给原生 BT 引擎兜底播放，见 app.js 的 btPlayAsync 回调）。
   ============================================================ */
var DIRECT_HEX40 = /^[a-f0-9]{40}$/i;
var DIRECT_B32 = /^[a-z2-7]{32}$/i;
var DIRECT_BTIH_RE = /btih:([a-f0-9]{40}|[a-z2-7]{32})/i;

/** 从任意一段文字里认出磁力 / infoHash（口径与电脑端 smart.mjs 一致）。
 *  优先级：完整 magnet > 文本中嵌的 magnet > 裸 40hex > 裸 32base32 > 关键词。
 *  ★ 裸 40hex 只在整段输入就是它时才认，避免把长英文标题误判成 hash。 */
function classifyInput(raw) {
  var s = String(raw == null ? '' : raw).trim();
  if (!s) return { kind: 'keyword', value: '' };
  if (/^magnet:\?/i.test(s)) return { kind: 'magnet', value: s, magnet: s };
  var embedded = s.match(/magnet:\?[^\s"'<>]+/i);
  if (embedded) return { kind: 'magnet', value: embedded[0], magnet: embedded[0] };
  var bare = s.replace(/^["'「<(\[]+|["'」>)\]]+$/g, '').trim();
  if (DIRECT_HEX40.test(bare)) return { kind: 'hash', value: bare, magnet: 'magnet:?xt=urn:btih:' + bare };
  if (DIRECT_B32.test(bare)) {
    var h32 = base32ToHex(bare);
    return { kind: 'hash', value: bare, magnet: 'magnet:?xt=urn:btih:' + (h32 || bare) };
  }
  if (/btih:/i.test(s)) {
    var m = DIRECT_BTIH_RE.exec(s);
    if (m) return { kind: 'hash', value: m[1], magnet: 'magnet:?xt=urn:btih:' + m[1] };
  }
  return { kind: 'keyword', value: s };
}

/* ---- bencode 解析（body 以 ISO-8859-1/latin1 取回，字节在 00–FF 一一对应） ---- */
function bdStrAt(s, p) {
  var q = p;
  while (s.charAt(q) !== ':') { q++; if (q - p > 30) throw new Error('bencode 长度字段非法'); }
  var len = Number(s.substring(p, q));
  if (!isFinite(len) || len < 0 || q + 1 + len > s.length) throw new Error('bencode 字符串越界');
  return { value: s.substring(q + 1, q + 1 + len), end: q + 1 + len };
}
function bdecode(s, p, depth) {
  depth = depth || 0;
  if (depth > 64) throw new Error('bencode 嵌套过深');
  var c = s.charAt(p);
  if (c === 'd') {
    p++;
    var o = {};
    while (s.charAt(p) !== 'e') {
      var k = bdecode(s, p, depth + 1); p = k.end;
      var v = bdecode(s, p, depth + 1); p = v.end;
      o[k.value] = v.value;
    }
    return { value: o, end: p + 1 };
  }
  if (c === 'l') {
    p++;
    var a = [];
    while (s.charAt(p) !== 'e') {
      var v2 = bdecode(s, p, depth + 1); a.push(v2.value); p = v2.end;
    }
    return { value: a, end: p + 1 };
  }
  if (c === 'i') {
    p++;
    var q2 = p; while (s.charAt(q2) !== 'e') q2++;
    return { value: Number(s.substring(p, q2)), end: q2 + 1 };
  }
  return bdStrAt(s, p);
}
/* latin1 字节串 → UTF-8 字符串（torrent 里的文件名是 UTF-8 编码的字节） */
function bytesToUtf8(str) {
  var bytes = [];
  for (var i = 0; i < str.length; i++) bytes.push(str.charCodeAt(i) & 0xff);
  try { return decodeURIComponent(escape(String.fromCharCode.apply(null, bytes))); }
  catch (e) { return str; }
}
var DIRECT_VIDEO_EXT = /\.(mp4|mkv|avi|rmvb|wmv|flv|mov|m2ts|mts|ts|webm|m4v|mpg|mpeg|iso|vob)$/i;
function parseTorrentLatin1(s) {
  var root = bdecode(s, 0, 0).value;
  var info = root && root.info;
  if (!info) throw new Error('不是合法的 torrent（缺 info）');
  var nameRaw = info.name || '';
  var name = bytesToUtf8(nameRaw);
  var rawFiles = info.files || [{ length: Number(info.length), path: [nameRaw] }];
  var files = [], off = 0, mediaCount = 0;
  for (var i = 0; i < rawFiles.length; i++) {
    var f = rawFiles[i];
    var len = Number(f.length) || 0;
    var pathArr = f.path || [f.name || nameRaw];
    var path = [];
    for (var j = 0; j < pathArr.length; j++) path.push(bytesToUtf8(pathArr[j]));
    var fname = path.join('/');
    var media = DIRECT_VIDEO_EXT.test(fname);
    if (media) mediaCount++;
    files.push({ index: i, name: fname, length: len, media: media });
    off += len;
  }
  var total = off || Number(info.length) || 0;
  return { name: name, length: total, files: files, mediaCount: mediaCount };
}

/* 公共 .torrent 缓存站（迅雷式 P2SP，不依赖 swarm）。
   与电脑端 lib/torrent.mjs 的 MIRRORS 同一份顺序。 */
var TORRENT_MIRRORS = [
  function (h) { return 'https://itorrents.org/torrent/' + h.toUpperCase() + '.torrent'; },
  function (h) { return 'https://itorrents.net/torrent/' + h.toUpperCase() + '.torrent'; },
  function (h) { return 'https://torcache.net/torrent/' + h.toUpperCase() + '.torrent'; },
  function (h) { return 'https://btcache.me/torrent/' + h.toUpperCase(); },
  function (h) { return 'https://btcache.me/torrent/' + h; }
];

/** 依次试缓存站，拿到能解析的 .torrent 就返回；每条 6s 硬超时。 */
function fetchTorrentMeta(hash, opts) {
  opts = opts || {};
  var fetcher = opts.fetcher;
  var h = normalizeHash(hash);
  if (!h) return Promise.resolve({ ok: false, error: 'infoHash 非法', tried: [] });
  if (!fetcher) return Promise.resolve({ ok: false, error: '缺少网络通道', tried: [] });
  var tried = [];
  var idx = 0;
  var DEADLINE = 6000;
  function withDeadline(p) {
    return new Promise(function (res) {
      var done = false;
      var t = setTimeout(function () { if (done) return; done = true; res({ __error: 'timeout' }); }, DEADLINE);
      Promise.resolve(p).then(function (v) { if (done) return; done = true; clearTimeout(t); res(v); },
        function (e) { if (done) return; done = true; clearTimeout(t); res({ __error: (e && e.message) || 'error' }); });
    });
  }
  function next() {
    if (idx >= TORRENT_MIRRORS.length) {
      return Promise.resolve({ ok: false, error: '缓存站都没命中（冷门种子需连 swarm 取元数据，可点播放由 BT 引擎获取）', tried: tried });
    }
    var url = TORRENT_MIRRORS[idx++](h);
    var pr;
    try { pr = fetcher(url, { charset: 'latin1' }); }
    catch (e) { pr = Promise.reject(e); }
    return withDeadline(pr).then(function (r) {
      if (r && r.__error) { tried.push(url + ' ' + r.__error); return next(); }
      if (!r || r.status !== 200) { tried.push(url + ' HTTP ' + ((r && r.status) || 0)); return next(); }
      var body = r.body || '';
      if (body.length < 40 || body.charAt(0) !== 'd') { tried.push(url + ' 非 bencode(' + body.length + 'B)'); return next(); }
      var parsed;
      try { parsed = parseTorrentLatin1(body); }
      catch (e2) { tried.push(url + ' 解析失败:' + (e2.message || '').slice(0, 40)); return next(); }
      return { ok: true, name: parsed.name, length: parsed.length, files: parsed.files,
               mediaCount: parsed.mediaCount, mirror: url, tried: tried };
    });
  }
  return next();
}

/** 统一直解析入口：识别输入 → 取缓存站元数据。peer metadata 不在 WebView 能力内。 */
function resolveDirect(raw, fetcher, opts) {
  var cls = classifyInput(raw);
  if (cls.kind === 'keyword') return Promise.resolve({ kind: 'keyword', value: cls.value });
  var h = hashFromMagnet(cls.magnet) || normalizeHash(cls.value);
  var magnet = clean(cls.magnet, '');
  return fetchTorrentMeta(h, { fetcher: fetcher }).then(function (meta) {
    return {
      kind: cls.kind, hash: h, magnet: magnet,
      name: meta.name || (h ? h.slice(0, 12) : ''),
      files: meta.files || [], length: meta.length || 0, mediaCount: meta.mediaCount || 0,
      mirror: meta.mirror || '', tried: meta.tried || [],
      ok: meta.ok, error: meta.error || ''
    };
  });
}

/* ---------------- 导出（移植 lib/query.mjs exportItems） ---------------- */
var EXPORT_COLS = [
  ['title', 'title'], ['magnet', 'magnet'], ['hash', 'hash'],
  ['size', 'size'], ['sizeText', 'sizeText'], ['seeders', 'seeders'],
  ['leechers', 'leechers'], ['source', 'source'], ['sourceLabel', 'sourceLabel'],
  ['cat', 'cat'], ['time', 'time']
];
function exportField(it, key) { return it && it[key] != null ? it[key] : ''; }
function csvCell(v) { var s = String(v); return /[",\n\r]/.test(s) ? '"' + s.replace(/"/g, '""') + '"' : s; }
function mdCell(v) { return String(v).replace(/\|/g, '\\|').replace(/\r?\n/g, ' '); }
function exportItems(items, format) {
  var list = Array.isArray(items) ? items : [];
  var fmt = String(format || 'json').toLowerCase();
  if (fmt === 'magnet') return list.map(function (it) { return String(it && it.magnet || ''); }).filter(Boolean).join('\n');
  if (fmt === 'csv') {
    var head = EXPORT_COLS.map(function (c) { return csvCell(c[1]); }).join(',');
    var rows = list.map(function (it) { return EXPORT_COLS.map(function (c) { return csvCell(exportField(it, c[0])); }).join(','); });
    return [head].concat(rows).join('\n');
  }
  if (fmt === 'md') {
    var mh = '| ' + EXPORT_COLS.map(function (c) { return c[1]; }).join(' | ') + ' |';
    var ms = '| ' + EXPORT_COLS.map(function () { return '---'; }).join(' | ') + ' |';
    var mr = list.map(function (it) { return '| ' + EXPORT_COLS.map(function (c) { return mdCell(exportField(it, c[0])); }).join(' | ') + ' |'; });
    return [mh, ms].concat(mr).join('\n');
  }
  return JSON.stringify(list, null, 2);
}

/* ---------------- 本地排序（移植 lib/query.mjs sortItems） ---------------- */
var ALIVE_RANK = { healthy: 0, ok: 1, weak: 2, leeching: 3, dead: 4, unknown: 5 };
function knownSeed(o) {
  if (o && o.alive && typeof o.alive.seeders === 'number') return o.alive.seeders;
  if (o && typeof o.seeders === 'number') return o.seeders;
  return null;
}
function sortItemsLocal(items, mode) {
  var list = Array.isArray(items) ? items : [];
  var m = ['smart', 'seeders', 'size', 'time', 'title'].indexOf(mode) >= 0 ? mode : 'smart';
  return list.map(function (x, i) { return { x: x, i: i }; }).sort(function (a, b) {
    var A = a.x || {}, B = b.x || {};
    var d = 0;
    if (m === 'seeders') d = (knownSeed(B) == null ? -1 : knownSeed(B)) - (knownSeed(A) == null ? -1 : knownSeed(A));
    else if (m === 'size') d = (Number(B.size) || 0) - (Number(A.size) || 0);
    else if (m === 'time') d = (Number(B.time) || 0) - (Number(A.time) || 0);
    else if (m === 'title') d = String(A.title || '').localeCompare(String(B.title || ''), 'zh');
    else {
      var ra = A.alive ? (ALIVE_RANK[A.alive.level] == null ? 5 : ALIVE_RANK[A.alive.level]) : 5;
      var rb = B.alive ? (ALIVE_RANK[B.alive.level] == null ? 5 : ALIVE_RANK[B.alive.level]) : 5;
      if (ra !== rb) { d = ra - rb; }
      else {
        var ta = A.relTier == null ? 2 : A.relTier, tb = B.relTier == null ? 2 : B.relTier;
        if (ta !== tb) d = tb - ta;
        else d = (knownSeed(B) == null ? -1 : knownSeed(B)) - (knownSeed(A) == null ? -1 : knownSeed(A)) || ((Number(B.size) || 0) - (Number(A.size) || 0));
      }
    }
    return d !== 0 ? d : a.i - b.i;
  }).map(function (o) { return o.x; });
}

window.MAG = {
  SOURCES: SOURCES, SOURCE_MAP: SOURCE_MAP, activeSources: activeSources,
  TYPE_LIST: TYPE_LIST, catType: catType,
  MAGNET_TRACKERS: MAGNET_TRACKERS, PROBE_TRACKERS: PROBE_TRACKERS,
  txt: txt, unesc: unesc, b64: b64, b64url: b64url, rc4Hex: rc4Hex, decodeEnt: decodeEnt, clean: clean,
  normalizeHash: normalizeHash, base32ToHex: base32ToHex,
  hashFromMagnet: hashFromMagnet, buildMagnet: buildMagnet, cleanMagnet: cleanMagnet,
  relevance: relevance, relevant: relevant, toHans: toHans, retryQueries: retryQueries,
  unshield: unshield, hasAntiScrapeShell: hasAntiScrapeShell,
  parseSizeText: parseSizeText, parseSize: parseSize, humanSize: humanSize, sinkDead: sinkDead,
  parseApibay: parseApibay, parseDmhy: parseDmhy,
  parseMikanList: parseMikanList, parseMikanDetail: parseMikanDetail,
  parseBtbtlaList: parseBtbtlaList, parseBtbtlaDetail: parseBtbtlaDetail, parseBtbtlaTdown: parseBtbtlaTdown,
  parseZhongziso: parseZhongziso,
  parseZzbList: parseZzbList, parseZzbDetail: parseZzbDetail,
  parseSobtList: parseSobtList, parseSobtDetail: parseSobtDetail,
  parseZhaociliList: parseZhaociliList, parseZhaociliDetail: parseZhaociliDetail,
  parseBtfoxList: parseBtfoxList, parseBtfoxDetail: parseBtfoxDetail,
  parseOmagnetList: parseOmagnetList, parseOmagnetDetail: parseOmagnetDetail,
  parseClbList: parseClbList, parseClbDetail: parseClbDetail,
  parseDabaicai: parseDabaicai,
  parseKnaben: parseKnaben, parseNyaa: parseNyaa, parseBt4g: parseBt4g,
  parseAnimetosho: parseAnimetosho, parseEztv: parseEztv,
  javdbExtractCode: javdbExtractCode, parseJavdbList: parseJavdbList, parseJavdbMagnets: parseJavdbMagnets,
  javdbPending: javdbPending,
  searchAll: searchAll, finalize: finalize, probeAlive: probeAlive,
  /* v7.37：导出以便「改配置 → 重建清单」可被调用与验证（测试与热重载都靠它） */
  buildSources: buildSources, BUILTIN_SOURCES: BUILTIN_SOURCES,
  parseAnnounce: parseAnnounce, classifyAlive: classifyAlive, sortByAlive: sortByAlive,
  announceUrl: announceUrl,
  /* 直解析 / 导出 / 排序（对齐电脑端 smart.mjs · query.mjs · torrent.mjs） */
  classifyInput: classifyInput, resolveDirect: resolveDirect, fetchTorrentMeta: fetchTorrentMeta,
  exportItems: exportItems, sortItemsLocal: sortItemsLocal, ALIVE_RANK: ALIVE_RANK
};
})();
