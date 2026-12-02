/**
 * 缩略图管线（macOS sips）
 *
 * 为什么需要：日历的 B 站封面单张 0.7–1.0MB（原图 1200px 的 PNG/JPG），
 * 投屏截图单张 1.9MB，页面网格里只显示 112–300px。
 * 直接原图直出 = 首屏几 MB，纯浪费。
 *
 * 规则：
 *   · 输出到调用方给的目录，文件名 = 原名（去扩展）+ `-<w>.jpg`，所以同一原图可有多档
 *   · 先写唯一临时名再 rename，避免中断留下 size>0 的半张图被当成已缓存
 *   · 生成失败抛错，由调用方回退到原图（宁可慢，不能坏）
 */
import fs from 'node:fs';
import fsp from 'node:fs/promises';
import path from 'node:path';
import { execFile } from 'node:child_process';

const SIPS = '/usr/bin/sips';

function run(bin, args, timeout = 15000) {
  return new Promise((resolve, reject) => {
    execFile(bin, args, { timeout }, (err, stdout) => (err ? reject(err) : resolve(stdout)));
  });
}

/** 解析请求里的宽度，限制在合理区间，防止 ?w=99999 触发巨大重编码 */
export function widthParam(value, { min = 120, max = 720, fallback = 0 } = {}) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0) return fallback;
  return Math.min(max, Math.max(min, Math.round(n)));
}

export function thumbName(srcAbs, width, ext = 'jpg') {
  const base = path.basename(srcAbs).replace(/\.(png|jpg|jpeg|webp|gif|heic)$/i, '');
  return `${base}-${width}.${ext}`;
}

/**
 * 确保缩略图存在，返回绝对路径。
 * @param {string} srcAbs 原图
 * @param {string} outDir 输出目录
 * @param {number} width 目标长边（px）
 */
export async function ensureThumb(srcAbs, outDir, width) {
  const out = path.join(outDir, thumbName(srcAbs, width));
  try {
    const st = await fsp.stat(out);
    if (st.size > 0) return out;
  } catch { /* 未缓存 */ }
  await fsp.mkdir(outDir, { recursive: true });
  const tmp = `${out}.${process.pid}.${Math.random().toString(16).slice(2, 8)}.tmp.jpg`;
  try {
    await run(SIPS, ['-Z', String(width), '-s', 'format', 'jpeg', '-s', 'formatOptions', '72', srcAbs, '--out', tmp]);
    const st = await fsp.stat(tmp);
    if (st.size <= 0) throw new Error('sips 产出为空');
    await fsp.rename(tmp, out);
    return out;
  } catch (e) {
    try { await fsp.unlink(tmp); } catch { /* 临时文件可能不存在 */ }
    throw e;
  }
}

/** 原图本身就很小时（<120KB），缩略图省不了多少，直接用原图更省一次磁盘。 */
export async function smallEnough(srcAbs, bytes = 120 * 1024) {
  try {
    const st = await fsp.stat(srcAbs);
    return st.size <= bytes;
  } catch {
    return false;
  }
}
