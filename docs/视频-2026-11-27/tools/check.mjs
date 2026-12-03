import { createRequire } from 'node:module';
import { pathToFileURL } from 'node:url';
import { mkdirSync } from 'node:fs';
const req = createRequire('/Users/wuwu/D盘/二号实验书/noop.js');
const { chromium } = req('playwright-core');
const CHROME = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
const b = await chromium.launch({ executablePath: CHROME, headless: true, args: ['--disable-gpu', '--hide-scrollbars', '--force-device-scale-factor=1'] });
const p = await b.newPage({ viewport: { width: 1080, height: 1920 }, deviceScaleFactor: 1 });
const errs = [];
p.on('pageerror', e => errs.push('pageerror: ' + e.message));
p.on('console', m => { if (m.type() === 'error' && !/favicon|404/.test(m.text())) errs.push('console: ' + m.text()); });
await p.goto(pathToFileURL(process.argv[2]).href + '?export=1', { waitUntil: 'load' });
await p.waitForFunction(() => window.READY === true, null, { timeout: 30000 });
mkdirSync('film/check', { recursive: true });
const times = [0.5, 3.2, 4.8, 6.5, 9.8, 12.5, 16.4, 18.0, 21.0, 22.4, 24.2, 26.0, 28.6, 31.0, 33.1, 35.5, 37.4];
for (const t of times) {
  await p.evaluate(x => window.renderAt(x), t);
  await p.screenshot({ path: `film/check/check-${String(t).replace('.', '_')}.png` });
}
const info = await p.evaluate(() => ({
  ready: window.READY,
  env: window.ENV && window.ENV.length,
  subs: window.SUBS && window.SUBS.length,
  bodyW: document.body.scrollWidth,
  bodyH: document.body.scrollHeight,
  scenes: [...document.querySelectorAll('.scene')].map(e => (getComputedStyle(e).opacity))
}));
console.log(JSON.stringify({ info, errs }, null, 2));
await b.close();
