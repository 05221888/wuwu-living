package com.wuwu.dafeizhu;

import android.content.Context;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 红果播放的原生落地端。
 *
 * 分工（刻意切开，别往一边挪）：
 *   JS 侧（assets/vod/hg-client.js）负责「取目录 + 取直链 + 拿 content key」——
 *   那是纯 HTTP + 签名计算，浏览器里跑得动，也方便随上游变化更新。
 *   Java 侧（本类 + HgDecrypt + HgStream）负责「下载 + 解密 + 减壳 + 本机供给」——
 *   那需要随机写文件与几十万次 AES，只有原生层做得了。
 *
 * 调用契约：
 *   JS:  DFZ.hgPrepare(reqId, url, contentKey, userAgent, referer)
 *   Java: 完成后 evaluateJavascript 调 window.__hgDone(reqId, payloadJson)
 *        payload = { ok:true, playUrl:'http://127.0.0.1:PORT/<token>', size, ms }
 *                | { ok:false, error:'...' }
 *
 * 为什么要走本机端口而不是 file:// ：VideoView 对 file:// 支持不稳，
 * 且没有 Range 就不能拖进度；本机端口同时解决这两件事（见 HgStream）。
 */
final class HgApi {

    private final WebView web;
    private final Context ctx;
    /** 下一次起播是从哪一层点进来的（网页在调 play 之前先 hgOrigin 一下）。 */
    private static String NEXT_ORIGIN = "board";
    /** 接口通道（榜单/详情/直链/弹幕）：短请求多，给 4 条，别被下载堵死。 */
    private final ExecutorService pool = Executors.newFixedThreadPool(4);
    /** 下载+解密通道：3 条并发（连滑换剧时队列里同时有好几部在备）。
     *  以前混在 2 条池里：预热 3 部 + 预取 2 集 + 弹幕窗口一起涌进来，
     *  一个签名接口要排在 6MB 下载后面，表现为「什么都慢」。 */
    private final ExecutorService dlPool = Executors.newFixedThreadPool(3);

    /**
     * 已解密的成品：contentKey → 文件绝对路径。
     *
     * key 只用 contentKey，不能掺片源 URL —— 红果的直链每次现取都带新的
     * 时效签名（ult/dy_q/l/n80_tk 每次都变），拿 URL 做 key 会导致
     * 缓存永远不命中，同一集每次点都重新下一遍（一集 6~12MB，很费流量）。
     * contentKey 是这一集的固定内容密钥，天然稳定。
     */
    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();

    /** 最多留几集：手机存储紧，一集 6~12MB；预取要备到 6 集，留 12 集才不会被自己删掉。 */
    private static final int KEEP_EPISODES = 4;
    /** 正在做的那一集：并发点播挂同一个任务，避免重复下载解密。 */
    private static final Map<String, Boolean> RUNNING = new ConcurrentHashMap<>();
    /** 正在边下边解的任务：contentKey → Job。命中就直接等它可播，别再下一份。 */
    private static final Map<String, HgProgressive.Job> GROWING = new ConcurrentHashMap<>();
    /** 当前用户正在等的那一集：新的一集一来，先把旧任务停下，别让它占着下载闸门。 */
    static volatile HgProgressive.Job CURRENT_JOB = null;

    /** 这一集是不是已经被用户新点的那一集顶掉了（顶掉了就别再抢下载闸门）。 */
    static boolean preemptedByOther(HgProgressive.Job j) {
        HgProgressive.Job c = CURRENT_JOB;
        return c != null && c != j && !c.isComplete() && !c.failed();
    }

    static void preemptCurrent(HgProgressive.Job next) {
        HgProgressive.Job prev = CURRENT_JOB;
        if (prev != null && prev != next && !prev.isComplete() && !prev.failed()) prev.park();
        CURRENT_JOB = next;
    }

    HgApi(WebView web) { this.web = web; this.ctx = web.getContext(); NetPolicy.init(this.ctx); }

    /** 成品缓存目录：应用私有，卸载即清，不占用户可见空间。 */
    private static File CACHE_DIR = null;
    private static File FILES_DIR = null;

    private File cacheDir() {
        File d = new File(ctx.getCacheDir(), "hg");
        if (!d.exists()) d.mkdirs();
        CACHE_DIR = d;
        FILES_DIR = ctx.getFilesDir();
        return d;
    }

    @JavascriptInterface
    public void hgPrepare(final String reqId, final String videoUrl, final String contentKey,
                          final String userAgent, final String referer) {
        hgPrepare(reqId, videoUrl, contentKey, userAgent, referer, "");
    }

    /** fg="1" = 正在播的这一集，要插到预取前面去。 */
    @JavascriptInterface
    public void hgPrepare(final String reqId, final String videoUrl, final String contentKey,
                          final String userAgent, final String referer, final String fg) {
        final String key = contentKey == null ? "" : contentKey.trim();
        final String id = reqId == null ? "" : reqId;
        final boolean foreground = "1".equals(fg);

        // ★ 先建目录：CACHE_DIR 由 cacheDir() 赋值，而下面的磁盘索引要读它。
        //   不在新进程里先调这一下，indexLookup() 会因 CACHE_DIR==null 直接返回 null，
        //   表现成「索引永远不命中、每次都重新下载」（实测踩到）。
        cacheDir();

        if (key.isEmpty() || videoUrl == null || videoUrl.isEmpty()) {
            done(id, false, null, 0, 0, "缺少片源地址或密钥");
            return;
        }
        // 缓存命中：同一集之前已经解好，直接给地址。
        // 先查内存表，miss 再查磁盘索引 —— 进程被系统回收后内存表是空的，
        // 但文件还在，这一步能省掉一次 6~12MB 的重新下载与解密。
        String hit = CACHE.get(key);
        if (hit == null) hit = indexLookup(key);
        if (hit != null && new File(hit).exists()) {
            try {
                // ★ 必须走 HgStream.register 拿新 token，不能拿文件名当地址。
                //   HgStream 是按 token 找文件的（FILES 表），直接拼文件名请求过去
                //   会被判 404 —— 界面上就是「解密成功但所有源都不可用」。
                //   这个缺陷是我加磁盘索引时引入的，只影响缓存命中路径。
                int port = HgStream.ensure(ctx);
                HgStream.Ready ready = HgStream.register(new File(hit), "");
                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("playUrl", "http://127.0.0.1:" + port + "/" + ready.token);
                o.put("cached", true);
                o.put("size", ready.size);
                android.util.Log.i("dafeizhu", "hgPrepare cache hit size=" + ready.size);
                bootSerialOff();
                call(id, o.toString());
            } catch (Exception e) {
                done(id, false, null, 0, 0, String.valueOf(e.getMessage()));
            }
            return;
        }

        android.util.Log.i("dafeizhu", "hgPrepare enter key=" + key + " url=" + String.valueOf(videoUrl).substring(0, Math.min(80, String.valueOf(videoUrl).length())));
        if (!NetPolicy.allowed(ctx)) {
            done(id, false, null, 0, 0, "已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi，已停止下载");
            return;
        }
        RUNNING.put(key, Boolean.TRUE);

        // 同一集已经在边下边解：等它到可播，绝不再下一份（两份抢带宽反而更慢）
        HgProgressive.Job live = GROWING.get(key);
        if (live != null && !live.failed()) {
            waitProgressive(id, live, foreground);
            return;
        }

        dlPool.execute(() -> {
            FG_TL.set(foreground);
            long t0 = System.currentTimeMillis();
            try {
                long total = probeSize(videoUrl, userAgent, referer);
                if (total <= 0) {
                    // 服务端不支持 Range：退回「整集下载 + 解密」的老路径
                    startLegacy(id, key, videoUrl, userAgent, referer, t0);
                    return;
                }
                startProgressive(id, key, videoUrl, userAgent, referer, total, foreground, t0);
            } catch (Throwable e) {
                android.util.Log.e("dafeizhu", "hgPrepare dispatch fail " + e.getMessage(), e);
                done(id, false, null, 0, System.currentTimeMillis() - t0, String.valueOf(e.getMessage()));
                RUNNING.remove(key);
            } finally {
                FG_TL.remove();
            }
        });
    }

    /**
     * 渐进路径：先把 moov 拿下、登记一条还在长的流，首段一解好就回调可播地址；
     * 剩余字节在后台继续下、继续解，播放器读到哪就等到哪。
     */
    private void startProgressive(final String id, final String key, final String videoUrl,
                                  final String userAgent, final String referer,
                                  final long total, final boolean foreground, final long t0) {
        File dest = null;
        HgStream.Feed feed = null;
        HgProgressive.Job job = null;
        try {
            String token = Long.toHexString(System.nanoTime());
            dest = new File(cacheDir(), token + ".mp4");
            java.io.RandomAccessFile raf = new java.io.RandomAccessFile(dest, "rw");
            raf.setLength(total);
            raf.close();

            int port = HgStream.ensure(ctx);
            HgStream.Ready ready = HgStream.registerGrowing(dest, total, "");
            final String playUrl = "http://127.0.0.1:" + port + "/" + ready.token;
            feed = HgStream.feedForUrl(playUrl);

            final File fDest = dest;
            final HgProgressive.Job[] self = new HgProgressive.Job[1];
            HgProgressive.Listener listener = new HgProgressive.Listener() {
                public void onPlayable(HgProgressive.Job j, String url, long size, long ms) {
                    android.util.Log.i("dafeizhu", "hgPrepare playable size=" + size + " ms=" + ms
                            + " ready=" + j.readyEnd());
                    bootSerialOff();
                    JSONObject o = new JSONObject();
                    try {
                        o.put("ok", true);
                        o.put("playUrl", url);
                        o.put("size", size);
                        o.put("ms", ms);
                        o.put("progressive", true);
                    } catch (Exception ignored) { }
                    call(id, o.toString());
                }

                public void onComplete(HgProgressive.Job j, String url, long size, long ms) {
                    if (CURRENT_JOB == j) CURRENT_JOB = null;
                    android.util.Log.i("dafeizhu", "hgPrepare complete size=" + size + " ms=" + ms);
                    cacheComplete(key, fDest);
                    GROWING.remove(key);
                    RUNNING.remove(key);
                    trimCache();
                }

                public void onFailed(HgProgressive.Job j, String url, String msg, boolean afterPlayable) {
                    if (CURRENT_JOB == j) CURRENT_JOB = null;
                    android.util.Log.w("dafeizhu", "hgPrepare stream fail after=" + afterPlayable + " " + msg);
                    if (!afterPlayable) {
                        done(id, false, null, 0, System.currentTimeMillis() - t0, msg);
                        GROWING.remove(key);
                        RUNNING.remove(key);
                        try { fDest.delete(); } catch (Throwable ignored) { }
                    } else {
                        js("window.__hgStreamFail&&window.__hgStreamFail("
                                + JSONObject.quote(url) + "," + JSONObject.quote(msg) + ")");
                    }
                }
            };
            job = new HgProgressive.Job(key, videoUrl, userAgent, referer, dest, total,
                    foreground, listener, playUrl, feed);
            self[0] = job;
            if (foreground) preemptCurrent(job);
            GROWING.put(key, job);
            feed.onDemand = job::resume;

            boolean fast;
            try {
                fast = job.prepareHeader();
            } catch (HgProgressive.NotFastStart nf) {
                android.util.Log.i("dafeizhu", "not faststart, fallback legacy: " + nf.getMessage());
                GROWING.remove(key);
                feed.fail("moov 不在文件头");
                try { dest.delete(); } catch (Throwable ignored) { }
                startLegacy(id, key, videoUrl, userAgent, referer, t0);
                return;
            }
            if (!fast) {
                GROWING.remove(key);
                feed.fail("moov 不在文件头");
                try { dest.delete(); } catch (Throwable ignored) { }
                startLegacy(id, key, videoUrl, userAgent, referer, t0);
                return;
            }
            job.start();
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "startProgressive fail " + e.getMessage(), e);
            if (job != null) GROWING.remove(key);
            if (feed != null) feed.fail(String.valueOf(e.getMessage()));
            if (dest != null) dest.delete();
            done(id, false, null, 0, System.currentTimeMillis() - t0, String.valueOf(e.getMessage()));
            RUNNING.remove(key);
        }
    }

    /** 等一个已经在跑的任务变成可播（同一集被点第二次、预取和起播撞在一起时走这里）。 */
    private void waitProgressive(final String id, final HgProgressive.Job job, final boolean foreground) {
        if (foreground) {
            job.promote();
            preemptCurrent(job);
        }
        pool.execute(() -> {
            long t0 = System.currentTimeMillis();
            long deadline = t0 + 30000;
            while (System.currentTimeMillis() < deadline) {
                if (job.failed()) {
                    done(id, false, null, 0, System.currentTimeMillis() - t0,
                            job.error() == null ? "本集加载失败" : job.error());
                    return;
                }
                if (job.playable() || job.isComplete()) {
                    if (!job.isComplete()) job.resume();
                    JSONObject o = new JSONObject();
                    try {
                        o.put("ok", true);
                        o.put("playUrl", job.playUrl);
                        o.put("size", job.total);
                        o.put("ms", System.currentTimeMillis() - t0);
                        o.put("progressive", !job.isComplete());
                    } catch (Exception ignored) { }
                    call(id, o.toString());
                    return;
                }
                try { Thread.sleep(120); } catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
            }
            done(id, false, null, 0, System.currentTimeMillis() - t0, "等待本集超时");
        });
    }

    /** 老路径：整集下载 → 整集解密。只在服务端不支持 Range / moov 不在文件头时兜底。 */
    private void startLegacy(final String id, final String key, final String videoUrl,
                             final String userAgent, final String referer, final long t0) {
        File ct = null;
        File out = null;
        long dlMs = 0;
        try {
            String token = Long.toHexString(System.nanoTime());
            ct = new File(cacheDir(), token + ".enc");
            out = new File(cacheDir(), token + ".mp4");

            download(videoUrl, userAgent, referer, ct);
            dlMs = System.currentTimeMillis() - t0;
            HgDecrypt.run(ct.getAbsolutePath(), key, out.getAbsolutePath());
            int defanged = HgDecrypt.defangColr(out);
            String vcodec = HgDecrypt.videoCodec(out);
            android.util.Log.i("dafeizhu", "defang colr=" + defanged + " codec=" + vcodec);
            long size = out.length();
            if (size < 4096) throw new RuntimeException("解密产物过小，片源可能不完整");

            if (ct.exists() && !ct.delete()) ct.deleteOnExit();

            int port = HgStream.ensure(ctx);
            HgStream.Ready ready = HgStream.register(out, "");
            String playUrl = "http://127.0.0.1:" + port + "/" + ready.token;
            cacheComplete(key, out);
            bootSerialOff();

            JSONObject o = new JSONObject();
            o.put("ok", true);
            o.put("playUrl", playUrl);
            o.put("size", size);
            o.put("ms", System.currentTimeMillis() - t0);
            android.util.Log.i("dafeizhu", "hgPrepare legacy ok size=" + size + " ms=" + (System.currentTimeMillis() - t0)
                    + " dl=" + dlMs + " dec=" + (System.currentTimeMillis() - t0 - dlMs));
            call(id, o.toString());
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "hgPrepare legacy fail " + e.getMessage(), e);
            if (ct != null) ct.delete();
            if (out != null) out.delete();
            done(id, false, null, 0, System.currentTimeMillis() - t0, String.valueOf(e.getMessage()));
        } finally {
            RUNNING.remove(key);
        }
    }

    /**
     * 同步问一句：这个本机播放地址背后的解密文件还在不在。
     * 网页那边会把 playUrl 缓存起来复用，但磁盘缓存可能被清理掉，
     * 缓存地址再拿去播就会 404（黑屏）。复用前先问这一下，不在就重新解。
     */
    /** 本机播放地址对应的解密文件（播放器优先直接放文件，绕开 http 流式解析）。 */
    static File localFileOf(String playUrl) {
        try {
            File f = HgStream.fileForUrl(playUrl);
            if (f != null) {
                // 缓存里的老文件是「没做过 colr 处理」的：这时直接放会崩解析器，
                // 所以每次起播前补一刀（同一个路径只做一次）
                String p = f.getAbsolutePath();
                if (!COLR_DONE.contains(p)) {
                    int n = HgDecrypt.defangColr(f);
                    COLR_DONE.add(p);
                    android.util.Log.i("dafeizhu", "defang(gate) " + n + " " + p);
                }
            }
            return f;
        } catch (Throwable e) { return null; }
    }

    private static final java.util.Set<String> COLR_DONE =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    @JavascriptInterface
    public boolean hgAlive(String playUrl) {
        try {
            if (playUrl == null) return false;
            int slash = playUrl.lastIndexOf('/');
            String token = slash >= 0 ? playUrl.substring(slash + 1) : playUrl;
            int q = token.indexOf('?');
            if (q >= 0) token = token.substring(0, q);
            java.io.File f = HgStream.fileOf(token);
            return f != null && f.exists();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 只查缓存、不发网络：contentKey 命中磁盘/内存就直接给可播地址，否则返回空串。
     * 网页把 vid→contentKey 存在 localStorage，冷启动后前几集文件还在，
     * 走这里能省掉「取直链」那一两个签名接口往返，起播快一大截。
     */
    @JavascriptInterface
    public String hgCached(String contentKey) {
        try {
            String key = contentKey == null ? "" : contentKey.trim();
            if (key.isEmpty()) return "";
            cacheDir();
            String hit = CACHE.get(key);
            if (hit == null) hit = indexLookup(key);
            if (hit == null || !new File(hit).exists()) return "";
            int port = HgStream.ensure(ctx);
            HgStream.Ready ready = HgStream.register(new File(hit), "");
            return "http://127.0.0.1:" + port + "/" + ready.token;
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 通用 HTTP（给红果客户端取目录用）。
     *
     * 为什么单独开一个而不是复用 /api-proxy ：红果的每个请求都要带六个签名头
     * （x-gorgon / x-khronos / x-ladon / x-argus / x-helios / x-medusa），
     * 而 /api-proxy 只透传 method/body/cookie，签名头会被丢掉，上游直接判无效。
     * WebBridge.http 能带 header，却只支持 GET；红果的设备注册与片源接口都是 POST。
     * 所以这里补一个「header + method + body 全支持」的通道。
     *
     * 回调：window.__hgDone(reqId, payloadJson)，payload = {status, text} | {status:0, error}
     */
    /**
     * 视频房：把红果这一集交给原生播放器全屏播。
     *
     * 为什么必须原生：红果只给 HEVC(1080p)，而本机 WebView 是 Chrome 83 ——
     * 它不支持 HEVC，<video> 拿 hevc 源只会播声音、画面全黑。
     * 原生 MediaPlayer 走的是硬件解码，这台机器放 1080p HEVC 毫无压力。
     */
    @JavascriptInterface
    public void hgPlay(final String url, final String title, final String ep,
                       final String sub, final int index, final int total, final String fid) {
        open(url, title, ep, sub, index, total, false, fid);
    }

    /** 刷剧（红果式竖滑推荐）点进剧：竖屏壳子播，下面带「横屏观看」。 */
    /** 网页标记这次起播的来源层：board / detail / search / mine / feed。 */
    @JavascriptInterface
    public void hgOrigin(final String o) {
        NEXT_ORIGIN = o == null || o.isEmpty() ? "board" : o;
    }

    @JavascriptInterface
    public void hgPlayV(final String url, final String title, final String ep,
                        final String sub, final int index, final int total, final String fid) {
        open(url, title, ep, sub, index, total, true, fid);
    }

    private void open(String url, String title, String ep, String sub,
                      int index, int total, boolean portrait, String fid) {
        if (url == null || url.isEmpty()) return;
        try {
            android.content.Intent it = new android.content.Intent(ctx, VideoActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            // 不带动画：点首页/开播是「直接出现」，别从右边推进来
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            it.putExtra("url", url);
            it.putExtra("title", title == null ? "" : title);
            it.putExtra("ep", ep == null ? "" : ep);
            it.putExtra("sub", sub == null ? "" : sub);
            it.putExtra("index", index);
            it.putExtra("total", total);
            it.putExtra("hongguo", true);
            it.putExtra("portrait", portrait);
            it.putExtra("fid", fid == null ? "" : fid);
            it.putExtra("origin", NEXT_ORIGIN);
            NEXT_ORIGIN = "board";
            ctx.startActivity(it);
            android.util.Log.i("dafeizhu", "hgPlay open portrait=" + portrait
                    + " index=" + index + "/" + total + " " + url);
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "hgPlay fail " + e.getMessage(), e);
        }
    }

    /** 刷剧的分类（live / comic）：网页切了标签才改，跟着 intent 传给播放器。 */
    private static String FEED_KIND = "live";

    @JavascriptInterface
    public void hgFeedKind(final String kind) {
        FEED_KIND = "comic".equals(kind) ? "comic" : "live";
    }

    /** 刷剧：一屏一部，从这部剧的第 1 集直接开播（真播视频，不是封面）。 */
    @JavascriptInterface
    public void hgFeedStart(final String url, final String title, final String blurb,
                            final int total, final String fid) {
        hgFeedStartAt(url, title, blurb, total, fid, 0);
    }

    /** 同上，但带上这一部在网页推荐列表里的下标：原生翻页/扩池都按它对齐。 */
    @JavascriptInterface
    public void hgFeedStartAt(final String url, final String title, final String blurb,
                              final int total, final String fid, final int index) {
        if (url == null || url.isEmpty()) return;
        try {
            android.content.Intent it = new android.content.Intent(ctx, VideoActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            // 不带动画：点首页/开播是「直接出现」，别从右边推进来
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            it.putExtra("url", url);
            it.putExtra("title", title == null ? "" : title);
            it.putExtra("blurb", blurb == null ? "" : blurb);
            it.putExtra("total", total);
            it.putExtra("index", 0);
            it.putExtra("fid", fid == null ? "" : fid);
            it.putExtra("hongguo", true);
            it.putExtra("portrait", true);
            it.putExtra("feed", true);
            it.putExtra("feedIndex", index);
            it.putExtra("kind", FEED_KIND);
            it.putExtra("origin", NEXT_ORIGIN);
            NEXT_ORIGIN = "board";
            ctx.startActivity(it);
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "hgFeedStart fail " + e.getMessage(), e);
        }
    }

    /** 播放器里的「搜红果」：网页把结果回给原生搜索框（只走红果自有源）。 */
    @JavascriptInterface
    public void hgSearchDone(final String json) {
        VideoActivity.pushSearchDone(json == null ? "{}" : json);
    }

    /** 搜红果里点了一部：网页回报是否接上了（失败时原生留在搜索框里报错）。 */
    @JavascriptInterface
    public void hgSearchPick(final String json) {
        VideoActivity.pushSearchPick(json == null ? "{}" : json);
    }

    /** 搜红果选中的片：地址/总集数已由网页备好，直接开一个竖屏播放器接着播。
     *  和 hgFeedStartAt 的区别是不进「刷剧」那层：搜索来的片没有推荐队列，
     *  当普通竖屏播放页用，返回就是退出播放器，不会掉进一条陌生的刷剧流。 */
    @JavascriptInterface
    public void hgSearchStart(final String url, final String title, final int total, final String fid) {
        if (url == null || url.isEmpty()) return;
        try {
            android.content.Intent it = new android.content.Intent(ctx, VideoActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            it.putExtra("url", url);
            it.putExtra("title", title == null ? "" : title);
            it.putExtra("blurb", "");
            it.putExtra("total", total);
            it.putExtra("index", 0);
            it.putExtra("fid", fid == null ? "" : fid);
            it.putExtra("hongguo", true);
            it.putExtra("portrait", true);
            it.putExtra("origin", "search");
            ctx.startActivity(it);
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "hgSearchStart fail " + e.getMessage(), e);
        }
    }

    /** 刷剧卡片：网页按列表下标推进来的一格（先元数据、后地址，可多次覆盖）。 */
    @JavascriptInterface
    public void hgFeedCard(final int index, final String json) {
        VideoActivity.pushFeedCard(index, json == null ? "{}" : json);
    }

    /** 刷剧：网页把「下一部剧第 1 集」备好了，交给正在刷的那个播放器。 */
    @JavascriptInterface
    public void hgFeedSetNext(final String url, final String title, final String blurb,
                              final int total, final String fid) {
        VideoActivity.pushFeedNext(url, title == null ? "" : title, blurb == null ? "" : blurb,
                total, fid == null ? "" : fid);
    }

    /** 刷剧：再往后一部也备好了（滑到下一部时立刻接得上的那部）。 */
    @JavascriptInterface
    public void hgFeedSetNext2(final String url, final String title, final String blurb,
                               final int total, final String fid) {
        VideoActivity.pushFeedNext2(url, title == null ? "" : title, blurb == null ? "" : blurb,
                total, fid == null ? "" : fid);
    }

    /** 红果弹幕：网页按集拉好评论流，交给播放器按时间轴飘。 */
    @JavascriptInterface
    public void hgSetDanmaku(final String json) {
        VideoActivity.pushDanmaku(json);
    }

    /** 网页那边收藏切换完成后，把按钮字改回来。 */
    @JavascriptInterface
    public void hgFeedFav(final boolean on) {
        VideoActivity.pushFeedFav(on);
    }

    /** 网页把当前这部剧的同系列（每一季的封面/热度/简介）推给刷剧播放器。 */
    @JavascriptInterface
    public void hgSeriesResult(final String fid, final String json) {
        VideoActivity.pushSeries(fid == null ? "" : fid, json == null ? "" : json);
    }

    /** 网页预取到下一集后，把地址交给正在播的落地播放器（它播完自己接上）。 */
    @JavascriptInterface
    public void hgSetNext(final String url, final int index, final int total, final String sub,
                          final String fid) {
        VideoActivity.pushNext(url, index, total, sub, fid == null ? "" : fid);
    }

    /** 当前这一集重解好的地址：原生卡住/解码失败时用它原地换，不重开播放器。 */
    @JavascriptInterface
    public void hgSetCur(final String url, final int index, final String fid) {
        VideoActivity.pushCur(url, index, fid == null ? "" : fid);
    }

    /** 上一集的地址：用户点「上一集」时网页现取，取到原地换，不重开播放器。 */
    @JavascriptInterface
    public void hgSetPrev(final String url, final int index, final int total, final String sub,
                          final String fid) {
        VideoActivity.pushPrev(url, index, total, sub, fid == null ? "" : fid);
    }

    @JavascriptInterface
    public void hgFetch(final String reqId, final String url, final String method,
                        final String headersJson, final String bodyBase64) {
        final String id = reqId == null ? "" : reqId;
        android.util.Log.i("dafeizhu", "hgFetch enter " + method + " " + url);
        if (!NetPolicy.allowed(ctx)) {
            android.util.Log.i("dafeizhu", "hgFetch blocked by net policy (mobile, wifi-only)");
            try {
                JSONObject o = new JSONObject();
                o.put("status", 0);
                o.put("error", "已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi，已拦截网络请求");
                call(id, o.toString());
            } catch (Exception ignored) { }
            return;
        }
        pool.execute(() -> {
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(25000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("Accept-Encoding", "identity");
                if (headersJson != null && headersJson.length() > 2) {
                    org.json.JSONObject h = new org.json.JSONObject(headersJson);
                    java.util.Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = h.optString(k, "");
                        if (v != null && v.length() > 0) c.setRequestProperty(k, v);
                    }
                }
                byte[] body = null;
                if (bodyBase64 != null && !bodyBase64.isEmpty()) {
                    body = android.util.Base64.decode(bodyBase64, android.util.Base64.DEFAULT);
                }
                boolean isPost = "POST".equalsIgnoreCase(method) || body != null;
                if (isPost) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    if (body != null) {
                        c.setFixedLengthStreamingMode(body.length);
                        OutputStream os = c.getOutputStream();
                        os.write(body);
                        os.flush();
                        os.close();
                    }
                }
                int code = c.getResponseCode();
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                StringBuilder sb = new StringBuilder();
                if (in != null) {
                    java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                    byte[] buf = new byte[1 << 14];
                    int n;
                    while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                    in.close();
                    sb.append(bo.toString("UTF-8"));
                }
                android.util.Log.i("dafeizhu", "hgFetch " + code + " len=" + sb.length() + " " + url);
                JSONObject o = new JSONObject();
                o.put("status", code);
                o.put("text", sb.toString());
                call(id, o.toString());
            } catch (Throwable e) {
                try {
                    JSONObject o = new JSONObject();
                    o.put("status", 0);
                    o.put("error", String.valueOf(e.getMessage()));
                    call(id, o.toString());
                } catch (Exception ignored) { }
            } finally {
                if (c != null) c.disconnect();
            }
        });
    }

    /**
     * 只保留最近 KEEP_EPISODES 集，按文件修改时间淘汰最旧的。
     *
     * 为什么要淘汰而不是「用就留着」：短剧一集 6~12MB，75 集全留能吃掉
     * 近 1GB。手机上这属于「用户看不见的垃圾」，必须在后台自己收敛。
     * 已经播完的集再点会重新解密（1~3 秒），这个代价远小于占满存储。
     */
    /**
     * 把「下次开屏要播的那一集」钉住：缓存淘汰时永远不删它。
     *
     * 不加这条时，片单会指着已经被淘汰的文件 —— 下一场照样要现下 8~23MB，
     * 实测三次里有一次 13 秒。钉住之后只要文件在，开屏就稳定 1.2~1.6 秒。
     */
    @JavascriptInterface
    public void hgBootKeep(final String contentKey) {
        try {
            FILES_DIR = ctx.getFilesDir();
            File f = new File(FILES_DIR, "boot.keep");
            java.io.FileOutputStream fo = new java.io.FileOutputStream(f, false);
            fo.write(String.valueOf(contentKey == null ? "" : contentKey).getBytes("UTF-8"));
            fo.close();
        } catch (Throwable ignored) { }
    }

    private static String bootKeepKey() {
        try {
            if (FILES_DIR == null) return "";
            File k = new File(FILES_DIR, "boot.keep");
            if (!k.isFile()) return "";
            byte[] b = new byte[(int) Math.min(4096, k.length())];
            java.io.FileInputStream in = new java.io.FileInputStream(k);
            int n = in.read(b); in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8").trim() : "";
        } catch (Throwable t) { return ""; }
    }

    /** 播放器退出时调一次：把缓存收敛到最近 12 集，顺手清掉中断留下的半截文件。 */
    static void trimNow() {
        try {
            File[] fs = cacheDirStatic();
            if (fs != null) {
                long now = System.currentTimeMillis();
                for (File f : fs) {
                    String n = f.getName();
                    if (n.endsWith(".enc") && now - f.lastModified() > 60_000L) {
                        f.delete();
                        continue;
                    }
                    // 没有 .ok 标记的 .mp4 是「边下边播」没下完的：进程都退了，留着也接不上
                    if (n.endsWith(".mp4") && !isCompleteFile(f)
                            && now - f.lastModified() > 3 * 60_000L
                            && !isGrowingPath(f.getAbsolutePath())) {
                        f.delete();
                    }
                }
            }
            trimCache();
        } catch (Throwable ignore) { }
    }

    private static boolean isGrowingPath(String path) {
        for (HgProgressive.Job j : GROWING.values()) {
            if (j != null && j.file != null && j.file.getAbsolutePath().equals(path)) return true;
        }
        return false;
    }

    /** 一集完整落地：打 .ok 标记、进内存/磁盘索引，然后按容量淘汰。 */
    static void cacheComplete(String key, File file) {
        if (file == null || !file.isFile()) return;
        try {
            new File(file.getAbsolutePath() + ".ok").createNewFile();
        } catch (Throwable ignored) { }
        CACHE.put(key, file.getAbsolutePath());
        indexPut(key, file.getAbsolutePath());
        trimCache();
    }

    /** 一集看完/换集：已下完就立刻删；还在下就记个标记，下完自己删。 */
    static void dropWhenDone(String playUrl) {
        if (playUrl == null || playUrl.isEmpty()) return;
        if (playUrl.startsWith("file://")) {
            try { dropFile(new File(java.net.URI.create(playUrl))); } catch (Throwable ignored) { }
            return;
        }
        HgStream.Feed feed = HgStream.feedForUrl(playUrl);
        if (feed == null) return;
        for (HgProgressive.Job j : GROWING.values()) {
            if (j.file != null && j.file.equals(feed.file)) {
                j.dropWhenDone();
                if (!j.isComplete()) j.dropNow();
                GROWING.remove(j.key, j);
                if (CURRENT_JOB == j) CURRENT_JOB = null;
                return;
            }
        }
        if (feed.complete) dropFile(feed.file);
    }

    static void dropFile(File f) {
        if (f == null || !f.isFile()) return;
        String path = f.getAbsolutePath();
        f.delete();
        new File(path + ".ok").delete();
        indexRemove(path);
        java.util.Iterator<Map.Entry<String, String>> it = CACHE.entrySet().iterator();
        while (it.hasNext()) {
            if (path.equals(it.next().getValue())) it.remove();
        }
        HgStream.forget(f);
    }

    static boolean isCompleteFile(File f) {
        return f != null && f.isFile() && new File(f.getAbsolutePath() + ".ok").isFile();
    }

    private static synchronized void trimCache() {
        File[] all = cacheDirStatic();
        if (all == null) return;
        java.util.List<File> vids = new java.util.ArrayList<>();
        long now = System.currentTimeMillis();
        for (File f : all) {
            if (!f.isFile() || !f.getName().endsWith(".mp4")) continue;
            if (f.length() <= 0) continue;
            vids.add(f);
        }
        if (vids.size() <= KEEP_EPISODES) return;
        java.util.Collections.sort(vids, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int drop = vids.size() - KEEP_EPISODES;
        String keepKey = bootKeepKey();
        String keepPath = keepKey.isEmpty() ? null : indexLookup(keepKey);
        for (int i = 0; i < drop && i < vids.size(); i++) {
            File f = vids.get(i);
            // 正在播/已排队的集不能删：删了本机服务就 404，换集会卡死
            if (HgStream.pinned(f)) continue;
            // 刚写进来 30 秒内的也不动：预取刚备好的下几集不能被当旧的淘汰
            if (now - f.lastModified() < 30_000L) continue;
            if (isGrowingPath(f.getAbsolutePath())) continue;
            // 开屏要播的那一集也不删
            if (keepPath != null && keepPath.equals(f.getAbsolutePath())) continue;
            String path = f.getAbsolutePath();
            f.delete();
            new File(path + ".ok").delete();
            indexRemove(path);
            java.util.Iterator<Map.Entry<String, String>> it = CACHE.entrySet().iterator();
            while (it.hasNext()) {
                if (path.equals(it.next().getValue())) it.remove();
            }
        }
    }

    // ==================== 磁盘索引（跨进程记忆）====================
    // 内容就是一个 properties：contentKey=文件名。故意不用 JSON：
    // 这里只存几十条极短映射，properties 的转义规则最省心，
    // 也不会因为某个 key 里有特殊字符导致整份索引读不出来。

    private static File indexFile() {
        return CACHE_DIR == null ? null : new File(CACHE_DIR, "index.properties");
    }

    private static String indexLookup(String key) {
        File f = indexFile();
        if (f == null || !f.exists()) return null;
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = new java.io.FileInputStream(f)) {
            p.load(in);
        } catch (Exception e) {
            return null;
        }
        String name = p.getProperty(key);
        if (name == null || name.isEmpty()) return null;
        File out = new File(CACHE_DIR, name);
        return out.exists() ? out.getAbsolutePath() : null;
    }

    private static void indexPut(String key, String path) {
        File f = indexFile();
        if (f == null) return;
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = new java.io.FileInputStream(f)) {
            p.load(in);
        } catch (Exception ignored) { }
        p.setProperty(key, new File(path).getName());
        try (OutputStream out = new java.io.FileOutputStream(f)) {
            p.store(out, "hongguo decrypted cache");
        } catch (Exception ignored) { }
    }

    private static void indexRemove(String path) {
        File f = indexFile();
        if (f == null || !f.exists()) return;
        String name = new File(path).getName();
        java.util.Properties p = new java.util.Properties();
        try (InputStream in = new java.io.FileInputStream(f)) {
            p.load(in);
        } catch (Exception ignored) { }
        java.util.Iterator<Object> it = p.keySet().iterator();
        while (it.hasNext()) {
            Object k = it.next();
            if (name.equals(p.getProperty((String) k))) it.remove();
        }
        try (OutputStream out = new java.io.FileOutputStream(f)) {
            p.store(out, "hongguo decrypted cache");
        } catch (Exception ignored) { }
    }

    /** 静态版目录列举（trimCache 是静态方法，拿不到 ctx）。 */
    private static File[] cacheDirStatic() {
        File d = CACHE_DIR;
        if (d == null || !d.exists()) return null;
        return d.listFiles();
    }

    /** 已解密的集列表（占了多少空间），供「清理」房间识别可删文件。 */
    @JavascriptInterface
    public String hgUsage() {
        long total = 0;
        int n = 0;
        File[] fs = cacheDir().listFiles();
        if (fs != null) {
            for (File f : fs) {
                if (!f.getName().endsWith(".mp4")) continue;
                total += f.length(); n++;
            }
        }
        try {
            JSONObject o = new JSONObject();
            o.put("files", n);
            o.put("bytes", total);
            return o.toString();
        } catch (Exception e) {
            return "{\"files\":0,\"bytes\":0}";
        }
    }

    @JavascriptInterface
    public void hgClear() {
        android.util.Log.i("dafeizhu", "hgClear enter");
        CACHE.clear();
        File[] fs = cacheDir().listFiles();
        int n = 0;
        if (fs != null) for (File f : fs) { f.delete(); n++; }
        android.util.Log.i("dafeizhu", "hgClear removed " + n + " files");
    }

    // ==================== 下载 ====================

    /**
     * 拉密文。**4 路 Range 并发**——这是目前冷启动最大的一笔开销：
     * 红果一集 6~17MB，单连接实测只有 1.5MB/s 左右（CDN 对单流限速），
     * 一部 8MB 的片子要 5.5 秒；拆成 4 段并发能到 3~4MB/s，同样一集 2 秒内。
     * 服务端不支持 Range / 中途失败就整体回退单流，保证不出现坏文件。
     */
    private static final int DL_PARTS = 8;           // 并发段数
    private static final long DL_MIN_SPLIT = 3L << 20; // 小于 3MB 不值得拆

    /**
     * 开屏这段时间只有一条下载能跑。
     *
     * 教训：光靠「谁先请求」排优先级不够 —— 首集还在下的第 2 秒，预取队列
     * 就会插进来解下一部，两条平分带宽，首帧从 4 秒拖到 10 秒（实测两次
     * 10.5s / 6.7s）。这里直接在原生层上锁：进程起来后第一条下载独占，
     * 等它解完（也就是正在播的这一集就绪）再放开，后面的预取才允许并行。
     */
    private static final ThreadLocal<Boolean> FG_TL = new ThreadLocal<>();
    private static final Object GATE_LOCK = new Object();
    private static boolean GATE_BUSY = false;
    private static int GATE_FG_WAIT = 0;

    /** 只在一条下载能跑；正在播的那一集可以插队（预取让路）。 */
    static void gateAcquire(boolean fg) throws InterruptedException {
        synchronized (GATE_LOCK) {
            if (fg) {
                GATE_FG_WAIT++;
                try {
                    while (GATE_BUSY) GATE_LOCK.wait();
                } finally { GATE_FG_WAIT--; }
                GATE_BUSY = true;
            } else {
                while (GATE_BUSY || GATE_FG_WAIT > 0) GATE_LOCK.wait();
                GATE_BUSY = true;
            }
        }
    }

    static void gateRelease() {
        synchronized (GATE_LOCK) { GATE_BUSY = false; GATE_LOCK.notifyAll(); }
    }

    /** 有没有前台（用户正在等的这一集）在排队。后台预取看到就让位。 */
    static boolean fgWaiting() {
        synchronized (GATE_LOCK) { return GATE_FG_WAIT > 0; }
    }
    private static volatile long BOOT_T = 0;
    private static volatile boolean BOOT_SERIAL = false;

    static void markBoot() {
        BOOT_T = System.currentTimeMillis();
        BOOT_SERIAL = true;
    }

    static void bootSerialOff() {
        if (!BOOT_SERIAL) return;
        BOOT_SERIAL = false;
    }

    private void download(String url, String ua, String referer, File dest) throws Exception {
        // ★ 全局只允许一条下载在跑（原来是「开屏 15 秒内独占」，实测不够）。
        //   红果 CDN 对同一台设备的并发非常敏感：两集同时下会直接 403，
        //   连正在播的那一集一起挂（表现是整屏白、再不出画面）。
        //   排队是公平锁，正在播的那一集排在队头，预取排在后面，不影响起播。
        gateAcquire(Boolean.TRUE.equals(FG_TL.get()));
        try {
            downloadInner(url, ua, referer, dest);
        } finally {
            gateRelease();
        }
    }

    private void downloadInner(String url, String ua, String referer, File dest) throws Exception {
        String uaFinal = ua != null && !ua.isEmpty() ? ua : "Mozilla/5.0 (Linux; Android 15)";
        long total = -1;
        try {
            total = probeSize(url, uaFinal, referer);
        } catch (Throwable ignore) { }
        if (total >= DL_MIN_SPLIT) {
            try {
                downloadParts(url, uaFinal, referer, dest, total);
                return;
            } catch (Throwable e) {
                android.util.Log.w("dafeizhu", "download split fail, fallback: " + e.getMessage());
                dest.delete();
            }
        }
        downloadOne(url, uaFinal, referer, dest);
    }

    /** 先要 1 个字节：206 + Content-Range 才认为支持分段，顺便拿到总长度。 */
    private long probeSize(String url, String ua, String referer) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", ua);
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Range", "bytes=0-0");
            if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            // 403/404 直接抛给上层换线路；别掉进 legacy 再整集下一次，白白多一轮 403
            if (code != 206 && code != 200) throw new Exception("片源 HTTP " + code);
            if (code == 200) return 0;   // 服务端不认 Range：交给 legacy 整集下
            String cr = c.getHeaderField("Content-Range");   // bytes 0-0/12345678
            if (cr == null) return -1;
            int i = cr.lastIndexOf('/');
            if (i < 0) return -1;
            return Long.parseLong(cr.substring(i + 1).trim());
        } finally {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** N 路并发把密文写到同一个文件的不同偏移上，最后校验总长度。 */
    private void downloadParts(String url, String ua, String referer, File dest, long total) throws Exception {
        final int parts = DL_PARTS;
        final long each = (total + parts - 1) / parts;
        java.io.RandomAccessFile raf = new java.io.RandomAccessFile(dest, "rw");
        raf.setLength(total);
        final java.util.concurrent.atomic.AtomicReference<Throwable> err = new java.util.concurrent.atomic.AtomicReference<>();
        Thread[] ts = new Thread[parts];
        for (int i = 0; i < parts; i++) {
            final long from = i * each;
            final long to = Math.min(total - 1, from + each - 1);
            if (from > to) break;
            ts[i] = new Thread(() -> {
                if (err.get() != null) return;
                try {
                    downloadRange(url, ua, referer, raf, from, to);
                } catch (Throwable e) {
                    err.compareAndSet(null, e);
                }
            });
            ts[i].setName("hgdl-" + i);
            ts[i].start();
        }
        for (Thread t : ts) if (t != null) t.join();
        long len = raf.length();
        raf.close();
        if (err.get() != null) throw new RuntimeException("分段下载失败：" + err.get().getMessage());
        if (len != total) throw new RuntimeException("分段下载长度不符 " + len + "/" + total);
    }

    private void downloadRange(String url, String ua, String referer,
                               java.io.RandomAccessFile raf, long from, long to) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "identity");
        c.setRequestProperty("Range", "bytes=" + from + "-" + to);
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        int code = c.getResponseCode();
        if (code != 206) throw new RuntimeException("分段 HTTP " + code);
        try (InputStream in = c.getInputStream()) {
            byte[] buf = new byte[1 << 16];
            long pos = from, want = to - from + 1, got = 0;
            int n;
            while (got < want && (n = in.read(buf, 0, (int) Math.min(buf.length, want - got))) > 0) {
                synchronized (raf) {
                    raf.seek(pos);
                    raf.write(buf, 0, n);
                }
                pos += n; got += n;
            }
            if (got < want) throw new RuntimeException("分段不完整 " + got + "/" + want);
        } finally {
            try { c.disconnect(); } catch (Exception ignored) { }
        }
    }

    /** 单流兜底（服务端不支持 Range 时走这条）。 */
    private void downloadOne(String url, String ua, String referer, File dest) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", ua);
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Encoding", "identity");
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        int code = c.getResponseCode();
        if (code >= 400) throw new RuntimeException("片源下载失败 HTTP " + code);
        long expect = c.getContentLength();
        InputStream in = c.getInputStream();
        OutputStream fo = new java.io.FileOutputStream(dest);
        try {
            byte[] buf = new byte[1 << 16];
            long got = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
                got += n;
            }
            // 少字节就直接判失败：不完整的密文解出来是坏文件，
            // 与其让用户看到花屏/黑屏，不如明确报「重试」。
            if (expect > 0 && got < expect) {
                throw new RuntimeException("下载不完整 " + got + "/" + expect);
            }
        } finally {
            try { fo.close(); } catch (Exception ignored) { }
            try { in.close(); } catch (Exception ignored) { }
            c.disconnect();
        }
    }

    // ==================== 回调 ====================

    /** 给网页推一条小事件（起播后下载中断之类），不占用 hgPrepare 的回调通道。 */
    private void js(final String code) {
        web.post(() -> {
            try { web.evaluateJavascript(code, null); } catch (Throwable ignored) { }
        });
    }

    private void done(String reqId, boolean ok, String playUrl, long size, long ms, String error) {        try {
            JSONObject o = new JSONObject();
            o.put("ok", ok);
            if (playUrl != null) o.put("playUrl", playUrl);
            o.put("size", size);
            o.put("ms", ms);
            if (error != null) o.put("error", error);
            call(reqId, o.toString());
        } catch (Exception ignored) { }
    }

    /** 回到 UI 线程执行 JS 回调：WebView 的 evaluateJavascript 必须在主线程。 */
    private void call(final String reqId, final String payload) {
        // 书房（番茄 App 通道）用 "fq" 前缀的 reqId，回调走另一条通道，
        // 避免和视频房的 __hgDone 抢同一个等待表。
        final boolean isFq = reqId != null && reqId.startsWith("fq");
        web.post(() -> {
            String fn = isFq ? "window.__dfzFqDone" : "window.__hgDone";
            String js = fn + " && " + fn + "(" + JSONObject.quote(reqId) + ","
                    + JSONObject.quote(payload) + ")";
            try { web.evaluateJavascript(js, null); } catch (Exception ignored) { }
        });
    }
}
