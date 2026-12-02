/**
 * 工具箱 —— 一些小而常用的事，不联网、不上传，在这台电脑上就算完。
 *
 * 页面本身全是前端计算（字数、正则、Base64、时间戳、颜色、磁力、图片压缩、随机）。
 * 只有一个接口需要服务端：二维码。浏览器里现画二维码要么引一个百来 KB 的库，
 * 要么自己实现 Reed-Solomon，都不划算；node 侧 qrcode 包直接吐 PNG，一个请求就够。
 */
import QRCode from 'qrcode';
import { PNG } from 'pngjs';
import gifenc from 'gifenc';
const { GIFEncoder, quantize, applyPalette } = gifenc;
import { readJson } from './http_body.mjs';

export const meta = { id: 'tools', name: '工具箱', color: '#B98B5E' };

const TOOL_COUNT = 14;

export async function init() {}

export async function summary() {
  return {
    count: TOOL_COUNT,
    text: '十四个小工具，都在本机跑',
  };
}

export async function handle(ctx) {
  const p = ctx.p;

  /* 二维码：/api/tools/qr?text=...&size=320 */
  if (p === '/api/tools/qr' && ctx.method === 'GET') {
    const text = (ctx.query.get('text') || '').trim();
    if (!text) return ctx.json(400, { ok: false, message: '要一段文字才能生成二维码' });
    if (text.length > 1200) return ctx.json(400, { ok: false, message: '太长了，二维码装不下（最多 1200 字）' });
    const size = Math.min(Math.max(parseInt(ctx.query.get('size'), 10) || 320, 120), 1024);
    const dark = '#12100c';
    const light = '#f4efe6';
    try {
      const buf = await QRCode.toBuffer(text, {
        type: 'png',
        width: size,
        margin: 1,
        errorCorrectionLevel: 'M',
        color: { dark, light },
      });
      ctx.res.writeHead(200, {
        'content-type': 'image/png',
        'content-length': buf.length,
        'cache-control': 'no-store',
      });
      ctx.res.end(buf);
      return true;
    } catch (e) {
      return ctx.json(400, { ok: false, message: '生成失败：' + ((e && e.message) || e) });
    }
  }


  /* 动图：网页那边把每帧画成 PNG（透明底也还在），这里只做打包。
     为什么不在浏览器里编：GIF 的调色板和 LZW 自己写容易出错，gifenc 十几 KB 就够。 */
  if (p === '/api/tools/gif' && ctx.method === 'POST') {
    let body;
    try {
      body = await readJson(ctx.req, { limit: 48 << 20 });
    } catch (e) {
      return ctx.json(400, { ok: false, message: (e && e.message) || '请求体读不进来' });
    }
    const list = Array.isArray(body.frames) ? body.frames : [];
    if (!list.length) return ctx.json(400, { ok: false, message: '至少给一帧' });
    if (list.length > 80) return ctx.json(400, { ok: false, message: '帧太多了，80 帧以内' });

    const delay = Math.min(Math.max(parseInt(body.delay, 10) || 140, 20), 5000);
    const loop = body.loop === false ? 1 : 0;

    const decoded = [];
    let W = 0;
    let H = 0;
    for (let i = 0; i < list.length; i += 1) {
      const raw = String(list[i] || '');
      const b64 = raw.replace(/^data:image\/png;base64,/, '');
      let png;
      try {
        png = PNG.sync.read(Buffer.from(b64, 'base64'));
      } catch {
        return ctx.json(400, { ok: false, message: `第 ${i + 1} 帧不是能读的 PNG` });
      }
      if (!W) { W = png.width; H = png.height; }
      if (png.width !== W || png.height !== H) return ctx.json(400, { ok: false, message: '几帧尺寸不一样，先统一尺寸' });
      if (W * H > 2_000_000) return ctx.json(400, { ok: false, message: '图太大了，200 万像素以内' });
      decoded.push(png.data);
    }

    try {
      const gif = GIFEncoder();
      for (const rgba of decoded) {
        const palette = quantize(rgba, 256, { format: 'rgba4444' });
        const index = applyPalette(rgba, palette, 'rgba4444');
        // 透明色排进调色板，GIF 才有真正的透明底（否则边缘会糊一层白）
        let ti = palette.findIndex((c) => c[3] === 0);
        if (ti < 0) ti = 0;
        gif.writeFrame(index, W, H, {
          palette, delay, dispose: 2,
          transparent: true, transparentIndex: ti,
          repeat: loop,
        });
      }
      gif.finish();
      const buf = Buffer.from(gif.bytes());
      ctx.res.writeHead(200, {
        'content-type': 'image/gif',
        'content-length': buf.length,
        'cache-control': 'no-store',
      });
      ctx.res.end(buf);
      return true;
    } catch (e) {
      return ctx.json(500, { ok: false, message: 'GIF 打包失败：' + ((e && e.message) || e) });
    }
  }

  return false;
}
