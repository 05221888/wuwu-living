import fs from 'node:fs';
const m = await import('/Users/wuwu/D盘/项目/五五客厅/lib/legado/index.mjs');
const core = m.__core;
const d = JSON.parse(fs.readFileSync('/Users/wuwu/D盘/项目/五五客厅/android/assets/book/sources.json','utf8'));
const map=(o,k)=>{const out={};for(const [a,b] of Object.entries(o||{})) out[k[a]||a]=b;return out;};
const toEngine=(s)=>({id:s.u,name:s.n,url:s.u,group:'',enabled:true,type:0,charset:'',header:s.h||'',cookie:'',bookUrlPattern:'',searchUrl:s.s||'',jsLib:s.jl||'',rules:{search:(s.r||{}).s||{},bookInfo:(s.r||{}).b||{},toc:map((s.r||{}).t,{list:'chapterList',name:'chapterName',url:'chapterUrl'}),content:(s.r||{}).c||{}}});
const s=d.sources.map(toEngine).find(x=>x.name.includes('官方正文'));

let pass=0,fail=0;
const t=(name,cond,extra='')=>{ if(cond){pass++;console.log('  PASS',name,extra);} else {fail++;console.log('  FAIL',name,extra);} };

// 1 搜索
const sr=await core.searchSource(s,'邪神序列',{page:1,timeoutMs:15000});
t('搜索返回结果', sr.ok && (sr.books||[]).length>0, `${(sr.books||[]).length}本`);
const b=(sr.books||[])[0];
t('书名正确', b && b.name==='恐怖游戏：妹妹觉醒我的邪神序列', b&&b.name);
t('作者正确', b && b.author==='一斤鱼子酱', b&&b.author);

// 2 详情
const bi=await core.bookInfo(s,b,{timeoutMs:20000});
t('详情成功', bi.ok && bi.name===b.name, bi.name);

// 3 目录
const tl=await core.chapterList(s,{...b,...bi},{timeoutMs:20000});
const ch=tl.chapters||[];
// 目录会随连载增长，不写死章节数：校验结构完整性（唯一、连续、可抽样）
const chIds=new Set(ch.map(x=>x.itemId||x.url||x.name));
t('目录 >= 50 章', ch.length>=50, `${ch.length}章`);
t('目录条目不重复', chIds.size===ch.length, `unique=${chIds.size}`);
t('首章标题正确', ch[0]&&ch[0].name.includes('妹妹觉醒邪神序列'), ch[0]&&ch[0].name);

// 4 正文（免费章）
for(const idx of [0,4,9]){
  const cc=await core.chapterContent(s,{...b,...bi},ch[idx],{timeoutMs:20000});
  const body=String(cc.content||'').replace(/\s+/g,'');
  const pua=[...body].filter(c=>{const n=c.charCodeAt(0);return n>=0xE000&&n<=0xF8FF;}).length;
  t(`第${idx+1}章正文>2000字且无乱码`, cc.ok && body.length>2000 && pua===0, `${body.length}字 PUA${pua}`);
}

// 5 付费章（应返回截断但可读）
const c11=await core.chapterContent(s,{...b,...bi},ch[10],{timeoutMs:20000});
const b11=String(c11.content||'').replace(/\s+/g,'');
const pua11=[...b11].filter(c=>{const n=c.charCodeAt(0);return n>=0xE000&&n<=0xF8FF;}).length;
t('第11章付费章不报错且可读', c11.ok && b11.length>50 && pua11===0, `${b11.length}字`);

// 6 另一本书
const sr2=await core.searchSource(s,'十日终焉',{page:1,timeoutMs:15000});
const b2=(sr2.books||[])[0];
t('第二本书搜到', b2 && b2.name==='十日终焉', b2&&b2.name);
if(b2){
  const bi2=await core.bookInfo(s,b2,{timeoutMs:20000});
  const tl2=await core.chapterList(s,{...b2,...bi2},{timeoutMs:20000});
  const c2=await core.chapterContent(s,{...b2,...bi2},(tl2.chapters||[])[0],{timeoutMs:20000});
  const body2=String(c2.content||'').replace(/\s+/g,'');
  const pua2=[...body2].filter(c=>{const n=c.charCodeAt(0);return n>=0xE000&&n<=0xF8FF;}).length;
  t('第二本正文可读', c2.ok && body2.length>1000 && pua2===0, `${body2.length}字`);
}

console.log(`\n结果: ${pass} PASS / ${fail} FAIL`);
process.exit(fail?1:0);
