/**
 * 影库 —— 「下载中心」和「媒体库」合成一个房间。
 *
 * 这两间本来就是一条线上的两头：一头把片子拉下来，一头把拉下来的片子认出来、配海报、续播。
 * 分成两个入口，用户每次都要先想「我要找的东西在哪一半」。现在一个入口两个分段：
 *   下载中（原 /download/）｜ 在库里（原 /library/）
 *
 * 为什么是「一个壳 + 两个原有页面」而不是重写：
 *   这两页各自 500–800 行，处理的是排队、断点、扫盘、刮削、续播这些容易出错的状态。
 *   重写一遍等于把两条成熟链路重新赌一次。壳只做三件事：分段切换、把子页面的头藏掉、
 *   把「加入下载 / 重新扫描」这类动作转发进去。数据、任务、进度全都还是原来的代码在管，
 *   所以这个合并不会让任何一条链路变脆。
 */
import { summary as downloadSummary } from './download.mjs';
import { summary as librarySummary } from './library.mjs';

export const meta = { id: 'media', name: '影库', color: '#8FA9C4' };

export async function init() {}

export async function summary() {
  let dl = null;
  let lib = null;
  try { dl = await downloadSummary(); } catch {}
  try { lib = await librarySummary(); } catch {}
  const active = (dl && (dl.active || 0) + (dl.waiting || 0)) || 0;
  const library = lib ? (lib.movies || 0) + (lib.series || 0) : 0;
  return {
    ready: true,
    path: '/media/',
    downloading: active,
    paused: (dl && dl.paused) || 0,
    done: (dl && dl.done) || 0,
    speed: (dl && dl.speed) || 0,
    library,
    files: (lib && lib.total) || 0,
    scraped: (lib && lib.scraped) || 0,
    // 首页左栏那格「下载」要显示正在下的那一条和百分比，所以把任务摘要一并带出去。
    total: (dl && dl.total) || 0,
    active: (dl && dl.active) || 0,
    tasks: (dl && Array.isArray(dl.tasks)) ? dl.tasks : [],
    text: active ? `${active} 个在下载 · 库里 ${library} 部` : `库里 ${library} 部`,
  };
}

/** 影库自己没有接口，全部转发给下面两间（/api/download/*、/api/library/* 照旧可用） */
export async function handle() {
  return false;
}
