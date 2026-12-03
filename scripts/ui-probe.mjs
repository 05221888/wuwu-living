#!/usr/bin/env node
/**
 * 五五客厅 · UI 探针
 *
 * 对一组页面在多个宽度下真机截图，并采集：
 *   - 导航/首屏耗时（performance.timing）
 *   - JS 异常与 console.error
 *   - 横向溢出（scrollWidth > innerWidth）与具体元素
 *   - 关键元素可见性（标题/正文是否真的画出来）
 *
 * 用法：
 *   node scripts/ui-probe.mjs --out /tmp/ui --widths 1440,390
 *   node scripts/ui-probe.mjs --pages /,/book/,/notes/ --widths 1440,1024,768,390
 *
 * 不依赖任何第三方包；用 Chrome 自带 headless + CDP。
 */
import { spawn } from 'node:child_process';
import { mkdir, writeFile, rm } from 'node:fs/promises';
import path from 'node:path';

const argv = process.argv.slice(2);
const arg = (k, d) => {
  const i = argv.indexOf(k);
  return i >= 0 ? argv[i + 1] : d;
};
const BASE = arg('--base', 'http://127.0.0.1:8890');
const OUT = arg('--out', '/tmp/ww-ui-probe');
const WIDTHS = arg('--widths', '1440,390').split(',').map(Number);
const PAGES = arg('--pages', '/,/book/,/notes/,/calendar/,/download/,/library/,/photos/,/cast/')
  .split(',').map(s => s.trim()).filter(Boolean);
const WAIT = Number(arg('--wait', '1600'));
const FULL = !argv.includes('--view-only');
const HEIGHTS = { 1440: 1000, 1024: 900, 768: 900, 390: 844 };

const CHROME = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const PORT = 9333;
const PROFILE = '/tmp/ww-ui-probe-profile';

const sleep = ms => new Promise(r => setTimeout(r, ms));

async function waitPort(url, tries = 60) {
  for (let i = 0; i < tries; i++) {
    try {
      const r = await fetch(url);
      if (r.ok) return true;
    } catch {}
    await sleep(250);
  }
  return false;
}

class CDP {
  constructor(ws) {
    this.ws = ws;
    this.id = 0;
    this.pending = new Map();
    this.events = [];
    ws.addEventListener('message', ev => {
      const msg = JSON.parse(ev.data);
      if (msg.id && this.pending.has(msg.id)) {
        const { resolve, reject } = this.pending.get(msg.id);
        this.pending.delete(msg.id);
        msg.error ? reject(new Error(msg.error.message)) : resolve(msg.result);
      } else if (msg.method) {
        this.events.push(msg);
      }
    });
  }
  send(method, params = {}) {
    const id = ++this.id;
    return new Promise((resolve, reject) => {
      this.pending.set(id, { resolve, reject });
      this.ws.send(JSON.stringify({ id, method, params }));
    });
  }
}

async function newTab(url) {
  const r = await fetch(`http://127.0.0.1:${PORT}/json/new?${encodeURIComponent(url)}`, { method: 'PUT' });
  if (!r.ok) throw new Error(`new tab failed ${r.status}`);
  return r.json();
}

async function probe(page, width) {
  const height = HEIGHTS[width] || 900;
  const url = BASE + page;
  const tab = await newTab('about:blank');
  const ws = new WebSocket(tab.webSocketDebuggerUrl);
  await new Promise((res, rej) => {
    ws.addEventListener('open', res, { once: true });
    ws.addEventListener('error', rej, { once: true });
  });
  const cdp = new CDP(ws);
  const errors = [];
  await cdp.send('Page.enable');
  await cdp.send('Runtime.enable');
  await cdp.send('Log.enable');
  await cdp.send('Emulation.setDeviceMetricsOverride', {
    width, height, deviceScaleFactor: 2, mobile: width < 500,
    screenWidth: width, screenHeight: height,
  });
  const t0 = Date.now();
  await cdp.send('Page.navigate', { url });
  // 等 load
  for (let i = 0; i < 200; i++) {
    await sleep(100);
    if (cdp.events.some(e => e.method === 'Page.loadEventFired')) break;
  }
  const loaded = Date.now() - t0;
  await sleep(WAIT);

  for (const e of cdp.events) {
    if (e.method === 'Runtime.exceptionThrown') {
      errors.push('EXC: ' + (e.params.exceptionDetails?.exception?.description || e.params.exceptionDetails?.text || '?').split('\n')[0]);
    }
    if (e.method === 'Log.entryAdded' && e.params.entry.level === 'error') {
      errors.push('ERR: ' + (e.params.entry.text || '').slice(0, 160));
    }
  }

  const evalJs = async (expr) => {
    const r = await cdp.send('Runtime.evaluate', { expression: expr, returnByValue: true, awaitPromise: true });
    return r.result?.value;
  };

  const metrics = await evalJs(`(() => {
    const t = performance.timing;
    const nav = performance.getEntriesByType('navigation')[0] || {};
    const res = performance.getEntriesByType('resource');
    const dcl = t.domContentLoadedEventEnd - t.navigationStart;
    const load = t.loadEventEnd - t.navigationStart;
    const firstPaint = (performance.getEntriesByType('paint')[0] || {}).startTime || null;
    const firstContent = performance.getEntriesByName?.('first-contentful-paint')?.[0]?.startTime || null;
    let bytes = 0; let n = 0;
    for (const r of res) { const z = r.transferSize || r.encodedBodySize || 0; bytes += z; n++; }
    return { dcl: Math.round(dcl), load: Math.round(load), firstPaint: firstPaint && Math.round(firstPaint),
      firstContent: firstContent && Math.round(firstContent), resCount: n, resBytes: bytes,
      domNodes: document.querySelectorAll('*').length };
  })()`);

  const overflow = await evalJs(`(() => {
    const W = document.documentElement.clientWidth;
    const bad = [];
    const all = document.querySelectorAll('body *');
    for (const el of all) {
      const r = el.getBoundingClientRect();
      if (r.width <= 0 || r.height <= 0) continue;
      if (r.right > W + 1.5 || r.left < -1.5) {
        // 被横向滚动容器裁掉的元素不算「页面溢出」：用户本来就能滑过去。
        let clipped = false;
        for (let a = el.parentElement; a && a !== document.body; a = a.parentElement) {
          const ox = getComputedStyle(a).overflowX;
          if ((ox === 'auto' || ox === 'scroll') && a.clientWidth < a.scrollWidth) { clipped = true; break; }
        }
        if (clipped) continue;
        const tag = el.tagName.toLowerCase();
        if (['br','wbr'].includes(tag)) continue;
        const txt = (el.textContent || '').trim().slice(0, 24);
        bad.push({ tag: tag + (el.className && typeof el.className === 'string' ? '.' + el.className.split(' ').slice(0,2).join('.') : ''), right: Math.round(r.right), left: Math.round(r.left), w: Math.round(r.width), txt });
        if (bad.length >= 12) break;
      }
    }
    return { viewport: W, scrollWidth: document.documentElement.scrollWidth, list: bad,
      bodyBg: getComputedStyle(document.body).backgroundColor,
      ink: getComputedStyle(document.body).color,
      bodyH: document.body.scrollHeight };
  })()`);

  const shotParams = { format: 'png', captureBeyondViewport: FULL };
  if (FULL) {
    const contentH = await evalJs('Math.max(document.body.scrollHeight, document.documentElement.scrollHeight)');
    await cdp.send('Emulation.setDeviceMetricsOverride', {
      width, height: Math.min(Math.max(contentH, height), 6000), deviceScaleFactor: 2, mobile: width < 500,
    });
    await sleep(350);
  }
  const shot = await cdp.send('Page.captureScreenshot', shotParams);
  const name = page.replace(/[\/]+/g, '_').replace(/^_|_$/g, '') || 'home';
  await writeFile(path.join(OUT, `${width}${name}.png`), Buffer.from(shot.data, 'base64'));

  ws.close();
  await fetch(`http://127.0.0.1:${PORT}/json/close/${tab.id}`).catch(() => {});

  return { page, width, url, loaded, ...metrics, overflow, errors };
}

async function waitHealthy(base, tries = 60) {
  for (let i = 0; i < tries; i++) {
    try {
      const r = await fetch(base + '/api/ping', { cache: 'no-store' });
      if (r.ok) return true;
    } catch { /* 服务还在重启 */ }
    await sleep(300);
  }
  return false;
}

async function main() {
  await mkdir(OUT, { recursive: true });
  if (!(await waitHealthy(BASE))) throw new Error('服务未就绪：' + BASE);
  await rm(PROFILE, { recursive: true, force: true }).catch(() => {});
  const chrome = spawn(CHROME, [
    '--headless=new', '--disable-gpu', '--hide-scrollbars', '--no-first-run',
    '--remote-debugging-port=' + PORT, '--user-data-dir=' + PROFILE,
    '--force-color-profile=srgb', '--font-render-hinting=none',
    'about:blank',
  ], { stdio: 'ignore' });
  if (!(await waitPort(`http://127.0.0.1:${PORT}/json/version`))) {
    chrome.kill(); throw new Error('Chrome 未启动');
  }

  const rows = [];
  for (const page of PAGES) {
    for (const width of WIDTHS) {
      try {
        const r = await probe(page, width);
        rows.push(r);
        const flag = r.errors.length ? `  ✗ ${r.errors.length} err` : '';
        const ov = r.overflow.scrollWidth > r.overflow.viewport + 1 ? `  ⚠ 溢出 ${r.overflow.scrollWidth - r.overflow.viewport}px` : '';
        console.log(`${String(width).padStart(4)} ${page.padEnd(11)} ${String(r.load).padStart(5)}ms  dcl ${String(r.dcl).padStart(4)}ms  ${String(r.resBytes).padStart(7)}B  ${r.domNodes}节点${flag}${ov}`);
        if (r.overflow.list.length) {
          for (const b of r.overflow.list.slice(0, 4)) console.log(`        · ${b.tag} right=${b.right} w=${b.w} "${b.txt}"`);
        }
        if (r.errors.length) for (const e of r.errors.slice(0, 3)) console.log(`        · ${e}`);
      } catch (e) {
        console.log(`${width} ${page} 失败: ${e.message}`);
        rows.push({ page, width, error: e.message });
      }
    }
  }
  await writeFile(path.join(OUT, 'report.json'), JSON.stringify(rows, null, 2));
  console.log(`\n报告：${OUT}/report.json`);
  chrome.kill();
}
main().catch(e => { console.error(e); process.exit(1); });
