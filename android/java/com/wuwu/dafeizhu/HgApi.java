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

    /** 最多留几集：手机存储紧，一集 6~12MB，75 集能吃掉 750MB。 */
    private static final int KEEP_EPISODES = 24;
    /** 正在做的那一集：并发点播挂同一个任务，避免重复下载解密。 */
    private static final Map<String, Boolean> RUNNING = new ConcurrentHashMap<>();

    HgApi(WebView web) { this.web = web; this.ctx = web.getContext(); }

    /** 成品缓存目录：应用私有，卸载即清，不占用户可见空间。 */
    private static File CACHE_DIR = null;

    private File cacheDir() {
        File d = new File(ctx.getCacheDir(), "hg");
        if (!d.exists()) d.mkdirs();
        CACHE_DIR = d;
        return d;
    }

    @JavascriptInterface
    public void hgPrepare(final String reqId, final String videoUrl, final String contentKey,
                          final String userAgent, final String referer) {
        final String key = contentKey == null ? "" : contentKey.trim();
        final String id = reqId == null ? "" : reqId;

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
                call(id, o.toString());
            } catch (Exception e) {
                done(id, false, null, 0, 0, String.valueOf(e.getMessage()));
            }
            return;
        }

        android.util.Log.i("dafeizhu", "hgPrepare enter key=" + key + " url=" + String.valueOf(videoUrl).substring(0, Math.min(80, String.valueOf(videoUrl).length())));
        RUNNING.put(key, Boolean.TRUE);
        dlPool.execute(() -> {
            long t0 = System.currentTimeMillis();
            File ct = null;
            File out = null;
            try {
                String token = Long.toHexString(System.nanoTime());
                ct = new File(cacheDir(), token + ".enc");
                out = new File(cacheDir(), token + ".mp4");

                download(videoUrl, userAgent, referer, ct);
                HgDecrypt.run(ct.getAbsolutePath(), key, out.getAbsolutePath());
                long size = out.length();
                if (size < 4096) throw new RuntimeException("解密产物过小，片源可能不完整");

                // 密文只用于解密，解完就删：手机存储比电脑紧，别留双份
                if (ct.exists() && !ct.delete()) ct.deleteOnExit();

                int port = HgStream.ensure(ctx);
                HgStream.Ready ready = HgStream.register(out, "");
                String playUrl = "http://127.0.0.1:" + port + "/" + ready.token;
                CACHE.put(key, out.getAbsolutePath());
                indexPut(key, out.getAbsolutePath());
                trimCache();

                JSONObject o = new JSONObject();
                o.put("ok", true);
                o.put("playUrl", playUrl);
                o.put("size", size);
                o.put("ms", System.currentTimeMillis() - t0);
                android.util.Log.i("dafeizhu", "hgPrepare ok size=" + size + " ms=" + (System.currentTimeMillis() - t0));
                call(id, o.toString());
            } catch (Throwable e) {
                android.util.Log.e("dafeizhu", "hgPrepare fail " + e.getMessage(), e);
                if (ct != null) ct.delete();
                if (out != null) out.delete();
                done(id, false, null, 0, System.currentTimeMillis() - t0, String.valueOf(e.getMessage()));
            } finally {
                RUNNING.remove(key);
            }
        });
    }

    /**
     * 同步问一句：这个本机播放地址背后的解密文件还在不在。
     * 网页那边会把 playUrl 缓存起来复用，但磁盘缓存可能被清理掉，
     * 缓存地址再拿去播就会 404（黑屏）。复用前先问这一下，不在就重新解。
     */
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
            it.putExtra("origin", NEXT_ORIGIN);
            NEXT_ORIGIN = "board";
            ctx.startActivity(it);
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "hgFeedStart fail " + e.getMessage(), e);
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
    private static synchronized void trimCache() {
        File[] fs = cacheDirStatic();
        if (fs == null || fs.length <= KEEP_EPISODES) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        int drop = fs.length - KEEP_EPISODES;
        for (int i = 0; i < drop; i++) {
            // 正在播/已排队的集不能删：删了本机服务就 404，换集会卡死
            if (HgStream.pinned(fs[i])) continue;
            String path = fs[i].getAbsolutePath();
            fs[i].delete();
            indexRemove(path);
            // 同步把映射清掉，否则命中一个已被删的路径会 404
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
            for (File f : fs) { total += f.length(); n++; }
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

    private void download(String url, String ua, String referer, File dest) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent",
                ua != null && !ua.isEmpty() ? ua : "Mozilla/5.0 (Linux; Android 15)");
        c.setRequestProperty("Accept", "*/*");
        if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
        int code = c.getResponseCode();
        if (code >= 400) throw new RuntimeException("片源下载失败 HTTP " + code);
        long expect = c.getContentLength();
        InputStream in = c.getInputStream();
        OutputStream fo = new FileOutputStream(dest);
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

    private void done(String reqId, boolean ok, String playUrl, long size, long ms, String error) {
        try {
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
        web.post(() -> {
            String js = "window.__hgDone && window.__hgDone(" + JSONObject.quote(reqId) + ","
                    + JSONObject.quote(payload) + ")";
            try { web.evaluateJavascript(js, null); } catch (Exception ignored) { }
        });
    }
}
