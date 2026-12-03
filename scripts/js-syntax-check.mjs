#!/usr/bin/env node
/**
 * 页面内联脚本语法体检。
 * 只会 new Function() 编译，不执行；用于改完 HTML/JS 后 1 秒内发现引号/括号错误。
 */
import fs from 'node:fs';
import path from 'node:path';

const dir = process.argv[2] || 'public';
const files = fs.readdirSync(dir).filter(f => f.endsWith('.html') && !f.includes('.bak'));
let bad = 0;
for (const f of files) {
  const html = fs.readFileSync(path.join(dir, f), 'utf8');
  const blocks = [...html.matchAll(/<script(?![^>]*src=)[^>]*>([\s\S]*?)<\/script>/g)].map(m => m[1]);
  blocks.forEach((code, i) => {
    if (!code.trim()) return;
    try {
      new Function(code);
    } catch (e) {
      bad++;
      const line = code.slice(0, e.message ? 0 : 0);
      console.log(`✗ ${f} script#${i + 1}: ${e.message}`);
    }
  });
}
console.log(bad ? `\n${bad} 处语法错误` : '全部内联脚本语法通过');
process.exit(bad ? 1 : 0);
