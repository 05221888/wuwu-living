/* 大肥猪 · 手机 Agent 的长期记忆
   照着 DSH 记忆 v2 的三层做的本地版：Core（常驻）/ Index（一行摘要）/ Archive（正文按需检索）
   检索打分 = 0.55 相关度(BM25 中英 bigram) + 0.25 时效 + 0.20 重要度；写入 ADD-only + 去重。 */
(function(){
  'use strict';
  var KEY = 'dfz_mem_v1';
  var mem = { ver:1, items:[] };

  function now(){ return Date.now(); }
  function uid(){ return 'm' + now().toString(36) + Math.random().toString(36).slice(2, 6); }

  function load(){
    try{
      var raw = localStorage.getItem(KEY);
      if(raw){ var o = JSON.parse(raw); if(o && o.items && o.items.length !== undefined) mem = o; }
    }catch(e){}
    if(!mem.items) mem.items = [];
    return mem;
  }
  function save(){
    try{ localStorage.setItem(KEY, JSON.stringify(mem)); }catch(e){}
  }

  /* ── 分词：中文按 bigram，英文数字按词 ── */
  function toks(s){
    s = String(s || '').toLowerCase();
    var out = [], re = /[a-z0-9_]+|[\u4e00-\u9fff]+/g, m;
    while((m = re.exec(s))){
      var w = m[0];
      if(/^[a-z0-9_]/.test(w)){ if(w.length > 1) out.push(w); continue; }
      if(w.length === 1){ out.push(w); continue; }
      for(var i = 0; i < w.length - 1; i++) out.push(w.slice(i, i + 2));
    }
    return out;
  }
  function setOf(arr){ var o = {}; for(var i = 0; i < arr.length; i++) o[arr[i]] = 1; return o; }
  function jaccard(a, b){
    var A = setOf(a), B = setOf(b), inter = 0, union = 0, k;
    for(k in A){ union++; if(B[k]) inter++; }
    for(k in B){ if(!A[k]) union++; }
    return union ? inter / union : 0;
  }

  /* ── 增删改（ADD-only：重复就 NOOP） ── */
  function add(o){
    o = o || {};
    var text = String(o.text || '').trim();
    if(!text) return { ok:false, why:'空' };
    var t = toks(text);
    for(var i = 0; i < mem.items.length; i++){
      var it = mem.items[i];
      if(jaccard(t, toks(it.text)) >= 0.86){
        it.t = Math.max(it.t, o.t || now());      // 只是复述，刷新时间
        save();
        return { ok:true, dup:true, item:it };
      }
    }
    var item = {
      id: uid(), t: o.t || now(),
      type: o.type || '事实',
      imp: Math.max(1, Math.min(5, parseInt(o.imp, 10) || 3)),
      text: text,
      tags: o.tags || '',
      pin: !!o.pin,
      src: o.src || '手动'
    };
    mem.items.push(item);
    save();
    return { ok:true, item:item };
  }
  function update(id, patch){
    for(var i = 0; i < mem.items.length; i++){
      if(mem.items[i].id === id){
        for(var k in patch) mem.items[i][k] = patch[k];
        save(); return true;
      }
    }
    return false;
  }
  function del(id){
    for(var i = 0; i < mem.items.length; i++){
      if(mem.items[i].id === id){ mem.items.splice(i, 1); save(); return true; }
    }
    return false;
  }
  function clear(){ mem.items = []; save(); }
  function all(){ return mem.items.slice(); }

  /* ── 检索 ── */
  function days(t){ return Math.max(0, (now() - t) / 86400000); }
  function search(q, k){
    k = k || 5;
    var items = mem.items;
    if(!items.length) return [];
    var qt = toks(q || '');
    if(!qt.length){
      return items.slice().sort(function(a, b){ return (b.pin - a.pin) || (b.t - a.t); }).slice(0, k);
    }
    var N = items.length, dfs = {}, i, j, docs = [];
    for(i = 0; i < items.length; i++){
      var tk = toks(items[i].text + ' ' + items[i].tags);
      var tf = {}, set = setOf(tk);
      for(j = 0; j < tk.length; j++) tf[tk[j]] = (tf[tk[j]] || 0) + 1;
      for(var key in set) dfs[key] = (dfs[key] || 0) + 1;
      docs.push({ it: items[i], tf: tf, len: tk.length });
    }
    var avg = 0; for(i = 0; i < docs.length; i++) avg += docs[i].len;
    avg = avg / (docs.length || 1) || 1;
    var qs = setOf(qt), maxIdf = 0;
    for(var qk in qs){ maxIdf += Math.log(1 + (N - (dfs[qk] || 0) + 0.5) / ((dfs[qk] || 0) + 0.5)); }
    maxIdf = maxIdf || 1;
    var k1 = 1.4, b = 0.72, scored = [];
    for(i = 0; i < docs.length; i++){
      var d = docs[i], raw = 0;
      for(var q2 in qs){
        var f = d.tf[q2] || 0;
        if(!f) continue;
        var idf = Math.log(1 + (N - (dfs[q2] || 0) + 0.5) / ((dfs[q2] || 0) + 0.5));
        raw += idf * (f * (k1 + 1)) / (f + k1 * (1 - b + b * d.len / avg));
      }
      var rel = Math.min(1, raw / maxIdf);
      var rec = Math.exp(-days(d.it.t) / 240);
      var imp = d.it.imp / 5;
      d.score = 0.55 * rel + 0.25 * rec + 0.20 * imp + (d.it.pin ? 0.12 : 0);
      d.rel = rel;
      scored.push(d);
    }
    scored.sort(function(x, y){ return y.score - x.score; });
    return scored.filter(function(x){ return x.rel > 0 || x.it.pin; }).slice(0, k).map(function(x){ return x.it; });
  }

  /* ── 注入系统提示 ── */
  function block(task, k){
    var lines = [], seen = {};
    function push(it, tag){
      if(!it || seen[it.id]) return;
      seen[it.id] = 1;
      lines.push('- [' + it.type + (tag ? '/' + tag : '') + '] ' + it.text);
    }
    var pins = mem.items.filter(function(x){ return x.pin; }).sort(function(a, b){ return b.imp - a.imp; });
    pins.slice(0, 10).forEach(function(x){ push(x, '常驻'); });
    search(task, k || 5).forEach(function(x){ push(x, ''); });
    if(!lines.length) return '';
    var body = lines.join('\n');
    if(body.length > 1600) body = body.slice(0, 1600) + '\n…（还有更多，需要时用 recall 查）';
    return '\n\n【关于用户的长期记忆】以下是你以前记住的事，回答和操作时直接用，不要重新问：' + '\n' + body;
  }

  /* ── 自动抽取（用户做完一件事后，后台跑一次） ── */
  function extractPrompt(){
    return [
      '你是记忆整理器。从下面这段「手机助手与用户」的交互里，抽取值得长期记住的稳定信息。',
      '只抽：用户偏好、习惯、常用地址/账号昵称、固定说法、设备与网络情况、明确让助手记住的规则。',
      '不抽：一次性任务、临时状态、密码/验证码/身份证等敏感信息、助手自己做了什么。',
      '每条要能独立看懂（别用"它""这个"）。同一件事只出一条。',
      '只输出 JSON 数组，格式 [{"type":"偏好","text":"…","imp":3}]；type 只能是 偏好/事实/习惯/规则，imp 是 1-5 的整数。没有可记的就输出 []。'
    ].join('\n');
  }
  function parseJsonArray(s){
    if(!s) return [];
    var t = String(s).replace(/^\s*```(?:json)?/i, '').replace(/```\s*$/, '');
    var a = t.indexOf('['), b = t.lastIndexOf(']');
    if(a < 0 || b <= a) return [];
    try{
      var arr = JSON.parse(t.slice(a, b + 1));
      return Array.isArray(arr) ? arr : [];
    }catch(e){ return []; }
  }

  window.MEM = {
    load: load, save: save,
    add: add, update: update, del: del, clear: clear, all: all,
    search: search, block: block,
    toks: toks, jaccard: jaccard,
    extractPrompt: extractPrompt, parseJsonArray: parseJsonArray,
    count: function(){ return mem.items.length; }
  };
  load();
})();
