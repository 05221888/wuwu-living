import fs from 'fs'; import vm from 'vm'; import crypto from 'crypto';
const src=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/vod/hg-client.js','utf8');
const sb={console,crypto:globalThis.crypto,TextEncoder,TextDecoder,fetch:globalThis.fetch,
 atob:s=>Buffer.from(s,'base64').toString('binary'),btoa:s=>Buffer.from(s,'binary').toString('base64'),
 setTimeout,clearTimeout,setInterval,clearInterval,Promise,Date,Math,JSON,Uint8Array,ArrayBuffer,DataView,Buffer,URL,URLSearchParams};
sb.globalThis=sb;sb.window=sb;sb.self=sb;
vm.createContext(sb);vm.runInContext(src,sb,{timeout:20000});
const IID='3990546000436396', DID='3990546000432300', KEY=Buffer.from('flY5b2j/80uRChQZD6qcBA==','base64');
const UA='com.phoenix.read/74532 (Linux; U; Android 11; zh_CN; SM-G9750; Build/V417IR;tt-ok/3.12.13.20)';
const md5=b=>crypto.createHash('md5').update(b).digest('hex');
let pass=0, fail=0;
function ck(name,cond,extra){ if(cond){pass++;console.log('PASS',name);} else {fail++;console.log('FAIL',name,extra||'');} }

// 1) 签名器可用
ck('签名器暴露 __hongguoLocalSign', typeof sb.__hongguoLocalSign==='function');

// 2) 复数参数必须失败（回归锁：防止以后又改回 item_ids）
{
  const u=`https://reading.snssdk.com/reading/reader/full/v1/?item_ids=7612563454271963673&aid=1967&install_id=${IID}&device_id=${DID}&device_platform=android`;
  const e=Math.floor(Date.now()/1000);
  const h=sb.__hongguoLocalSign(u,null,e,{device_id:DID,install_id:IID,aid:1967});
  const r=await fetch(u,{headers:{'User-Agent':UA,'x-ss-stub':md5(''),'x-gorgon':h['x-gorgon'],'x-khronos':h['x-khronos']}});
  const t=await r.text();
  ck('复数 item_ids 返回非正文（回归锁）', t.length===0 || /101003|PARAM_INVALID/.test(t), `len=${t.length}`);
}

// 3) 单数 item_id 返回 code 0 且有 content
let item='7612563454271963673';
{
  const u=`https://reading.snssdk.com/reading/reader/full/v1/?item_id=${item}&aid=1967&install_id=${IID}&device_id=${DID}&device_platform=android`;
  const e=Math.floor(Date.now()/1000);
  const h=sb.__hongguoLocalSign(u,null,e,{device_id:DID,install_id:IID,aid:1967});
  const r=await fetch(u,{headers:{'User-Agent':UA,'x-ss-stub':md5(''),'x-gorgon':h['x-gorgon'],'x-khronos':h['x-khronos']}});
  const j=JSON.parse(await r.text());
  ck('单数 item_id 返回 code=0', j.code===0, 'code='+j.code);
  ck('单数 item_id 有 content', !!(j.data&&j.data.content), 'len='+(j.data&&j.data.content||'').length);

  // 4) AES 解密后是中文
  const raw=Buffer.from(j.data.content,'base64');
  const d=crypto.createDecipheriv('aes-128-cbc',KEY,KEY);
  const out=Buffer.concat([d.update(raw),d.final()]).toString('utf8');
  ck('AES-128-CBC(key=IV) 解出中文', /[\u4e00-\u9fa5]{10,}/.test(out));
  ck('解密结果含 <article>', /<article/i.test(out));
}

// 5) fq-app.js 模块完整性
{
  const m=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/fq-app.js','utf8');
  ck('fq-app 用 TextDecoder 解 UTF-8', /TextDecoder\('utf-8'\)/.test(m));
  ck('fq-app 不用逐字节 fromCharCode 拼正文', !/for \(var i = 0; i < plain\.length; i\+\+\) html \+= String\.fromCharCode/.test(m));
  ck('fq-app 用单数 item_id', /item_id=' \+ itemId/.test(m));
  ck('fq-app 有章节 LRU 缓存', /chapterCache/.test(m));
  ck('fq-app 走原生 hgFetch', /HG\.hgFetch/.test(m));
}

// 6) index.html 关键接线
{
  const h=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/index.html','utf8');
  ck('index 引入 fq-app.js', /book\/fq-app\.js/.test(h));
  ck('index 有番茄在线入口', /DFZONLINE/.test(h));
  ck('index 有继续阅读', /DFZONRESUME/.test(h));
  ck('index 有加书架', /DFZONADD/.test(h));
  ck('阅读器对在线书也预取下一章', /prefetchChapter\(d\.id, c\.next\)/.test(h) && /bookApi\(id\)\.content/.test(h));
  ck('FQAPP 有 40 章 LRU 缓存', /CACHE_MAX = 40/.test(fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/fq-app.js','utf8')));
  ck('index 二维数组目录解析', /Array\.isArray\(vol\)/.test(h) || /Array\.isArray\(vol\)/.test(fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/fq-app.js','utf8')));
}

// 7) 全屏阅读器复用（在线书走同一套阅读器，不再缩在书架下方）
{
  const h=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/index.html','utf8');
  ck('有 FQON_BOOK 适配器', /var FQON_BOOK = \{/.test(h));
  ck('适配器实现 detail', /detail: function \(id\)/.test(h));
  ck('适配器实现 content', /content: function \(id, i\)/.test(h));
  ck('阅读器按 id 分流 bookApi', /function bookApi\(id\)/.test(h));
  ck('openChapter 走 bookApi', /bookApi\(d\.id\)\.content/.test(h));
  ck('prefetch 走 bookApi', /bookApi\(id\)\.content/.test(h));
  ck('点读这本进全屏阅读器', /openFqOnlineReader\(b\)/.test(h) && /FQON\.lastList\[idx2\]/.test(h));
  ck('书架 fqon 书进全屏阅读器', /openFqOnlineReader\(\{/.test(h));
  ck('阅读器内目录浮层', /showFqDirSheet/.test(h));
  ck('在线书退出回书架', /在线书没有「目录页」/.test(h));
  ck('在线书自动进书架', /自动进书架/.test(h));
}


// 8) 本轮修复的回归锁（每条都对应一个真实踩过的坑）
{
  const h=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/index.html','utf8');
  const app=fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/fq-app.js','utf8');
  ck('renderFqOnline 存在（曾被误删导致按钮无反应）', /function renderFqOnline\(/.test(h));
  ck('paintFqSearch 存在', /function paintFqSearch\(/.test(h));
  ck('FQON 状态容器存在', /var FQON = \{/.test(h));
  ck('FQON_BOOK 适配器存在（曾被误删导致读这本无反应）', /var FQON_BOOK = \{/.test(h));
  ck('openFqOnlineReader 存在', /function openFqOnlineReader\(/.test(h));
  ck('FQOFF_BOOK 适配器存在', /var FQOFF_BOOK = \{/.test(h));
  ck('搜索结果用 document 级委托（box.onclick 会被冲掉）', /document\.addEventListener\('click',[\s\S]{0,400}data-fqon/.test(h));
  ck('目录缓存 catCache（翻章不重拉 194KB）', /var catCache = \{\}/.test(app));
  ck('目录并发去重 catInflight', /var catInflight = \{\}/.test(app));
  ck('章节失败自动重试 chapterOnce', /function chapterOnce\(/.test(app));
  ck('字号持久化 dfz_fsize', /dfz_fsize/.test(h));
  ck('目录分页 DIR_PAGE（2226 章不一次铺完）', /var DIR_PAGE = 120/.test(h));
  ck('离线库读不到时回退在线', /回退到在线通道/.test(h));
}

console.log(`\n结果: PASS ${pass} / FAIL ${fail}`);
process.exit(fail?1:0);
