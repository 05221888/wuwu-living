import fs from 'node:fs';
const P='/Users/wuwu/D盘/项目/五五客厅/android/assets/book/sources.json';
const d=JSON.parse(fs.readFileSync(P,'utf8'));
const m=JSON.parse(fs.readFileSync('/Users/wuwu/D盘/番茄小说书源/glyphmap.json','utf8'));
const items=Object.entries(m).sort((a,b)=>parseInt(a[0],16)-parseInt(b[0],16));
const pua=items.map(([k])=>String.fromCharCode(parseInt(k,16))).join('');
const tgt=items.map(([,v])=>v).join('');
const ue=s=>[...s].map(c=>'\\u'+c.charCodeAt(0).toString(16).padStart(4,'0')).join('');
const KNOWN='dc027189e0ba4cd';

const contentRule = `@js:var P='${ue(pua)}',T='${ue(tgt)}',FONT='${KNOWN}';
function dec(s){var o='';for(var i=0;i<s.length;i++){var c=s.charCodeAt(i),j=(c>=0xE000&&c<=0xF8FF)?P.indexOf(s[i]):-1;o+=j>=0?T[j]:s[i];}return o;}
var raw=String(result||'');
if(raw.length<200){try{raw=String(java.ajax(String(chapter.url||'')));}catch(e){raw='';}}
var fid=(raw.match(/awesome-font\\/c\\/([0-9a-f]+)/)||[])[1]||'';
var ps=[],re=/<p>(.*?)<\\/p>/g,k;
while((k=re.exec(raw)))ps.push(dec(k[1]));
if(!ps.length)ps.push(dec(raw.replace(/<[^>]+>/g,'')));
var out=ps.join('\\n');
var left=0;for(var q=0;q<out.length;q++){var cc=out.charCodeAt(q);if(cc>=0xE000&&cc<=0xF8FF)left++;}
if(left>0&&fid&&fid!==FONT){out='【番茄字体已更新 fontId='+fid+'，本机映射表需同步，正文暂不可读】\\n'+out;}
out;`;

const source = {
  n: '🍅番茄小说·官方正文（可解码）',
  u: 'https://fanqienovel.com',
  s: 'https://novel.snssdk.com/api/novel/channel/homepage/search/search/v1/?device_platform=android&parent_enterfrom=novel_channel_search.tab.&offset={{(page-1)*10}}&aid=1967&q={{key}}',
  h: JSON.stringify({'User-Agent':'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36'}),
  r: {
    s: {
      bookList: '$.data.ret_data[*]',
      name: '$.title##<em>|</em>|《|》',
      author: '$.author##</?em>',
      intro: '$.abstract',
      kind: '$.category',
      bookUrl: 'https://fanqienovel.com/api/book/info?bookId={{$.book_id}}',
      coverUrl: '$.thumb_url',
      lastChapter: '$.last_chapter_title',
      wordCount: '$.word_number',
    },
    b: {
      name: '$.data.bookName', author: '$.data.author', coverUrl: '$.data.thumbUri',
      intro: '$.data.abstract', kind: '$.data.completeCategory',
      lastChapter: '$.data.lastChapterTitle', wordCount: '$.data.wordNumber',
      tocUrl: `@js:var mm=String(book.bookUrl||'').match(/bookId=(\\d+)/);
'https://fanqienovel.com/api/reader/directory/detail?bookId='+(mm?mm[1]:'');`,
    },
    t: { list: '$.data.chapterListWithVolume[*][*]', name: '$.title', url: 'https://fanqienovel.com/reader/{{$.itemId}}' },
    c: { content: contentRule },
  },
};
d.sources = d.sources.filter(x => !x.n.includes('番茄小说·官方正文'));
d.sources.unshift(source);
d.n = d.sources.length;
fs.writeFileSync(P, JSON.stringify(d));
console.log('源数', d.n, '| 规则', contentRule.length);
