package com.wuwu.dafeizhu;

import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Iterator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.GZIPInputStream;

/** 给网页用的原生 HTTP：绕开 CORS / 混合内容限制，网页逻辑不用改。 */
public class WebBridge {
    private final WebView web;
    private final android.content.Context ctx;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);

    public WebBridge(WebView web) { this.web = web; this.ctx = web.getContext(); }

    @JavascriptInterface
    public void copy(final String text) {
        web.post(() -> {
            try {
                android.content.ClipboardManager cm = (android.content.ClipboardManager) ctx.getSystemService(android.content.Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(android.content.ClipData.newPlainText("magnet", text));
                android.widget.Toast.makeText(ctx, "磁力已复制", android.widget.Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "copy fail", e);
            }
        });
    }

    @JavascriptInterface
    public void openMagnet(final String url) {
        web.post(() -> {
            try {
                android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
            } catch (Exception e) {
                android.widget.Toast.makeText(ctx, "手机上没装能接磁力的下载器", android.widget.Toast.LENGTH_LONG).show();
            }
        });
    }

    /** 首页内嵌预览：网页把已解密的本地 mp4 交给原生 VideoView（HEVC 网页解不了）。 */
    @JavascriptInterface
    public void homeVideoShow(final String url, final float topCss, final float heightCss, final boolean muted) {
        if (ctx instanceof RoomWebActivity) {
            ((RoomWebActivity) ctx).homeVideoShow(url, topCss, heightCss, muted);
        }
    }

    @JavascriptInterface
    public void homeVideoHide() {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoHide();
    }

    @JavascriptInterface
    public void homeVideoPause() {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoPause();
    }

    @JavascriptInterface
    public void homeVideoResume() {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoResume();
    }

    @JavascriptInterface
    public void homeVideoToggle() {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoToggle();
    }

    @JavascriptInterface
    public void homeVideoMute(final boolean muted) {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoMute(muted);
    }

    /** 网页里 input 聚焦后强制唤起输入法（WebView 有时不弹）。 */
    /** 视频房全屏：横屏 + 沉浸式；false 时恢复竖屏。 */
    @JavascriptInterface
    public void setLandscape(final boolean on) {
        web.post(() -> {
            try {
                android.app.Activity a = (android.app.Activity) ctx;
                if (on) {
                    a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                    web.evaluateJavascript("document.body.classList.add('dfz-fs')", null);
                    a.getWindow().getDecorView().setSystemUiVisibility(
                            android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                    | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                                    | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
                } else {
                    a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                    a.getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
                    web.evaluateJavascript("document.body.classList.remove('dfz-fs');document.body.classList.remove('is-fullscreen');if(window.__dfzSyncFs)window.__dfzSyncFs(false);", null);
                }
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "landscape fail", e);
            }
        });
    }

    /** 当前曲目封面，写进系统媒体会话，灵动岛就显示唱片图而不是应用图标。 */
    @JavascriptInterface
    public void art(final String url) {
        NowPlaying.artUrl = url == null ? "" : url;
        IslandService.ensure(ctx);
    }

    /** 音乐页的播放卡是否展开：前台时胶囊让位，退到后台照样显示。 */
    @JavascriptInterface
    public void islandPage(final boolean open) {
        NowPlaying.pageOpen = open;
    }

    /** 网页播放器把「正在播放」推上来，供顶部灵动岛显示。 */
    @JavascriptInterface
    public void now(final String title, final String artist, final boolean playing,
                    final int posMs, final int durMs) {
        NowPlaying.webRef = new java.lang.ref.WeakReference<>(web);
        NowPlaying.push(title, artist, playing, posMs, durMs, true);
        if (playing && !title.isEmpty()) IslandService.ensure(ctx);
    }

    @JavascriptInterface
    public void showKeyboard() {
        web.post(() -> {
            try {
                web.setFocusableInTouchMode(true);
                web.requestFocus();
                // 部分输入法（如微信输入法）在软键盘模式未显式置位时只给候选条、不给面板
                if (ctx instanceof android.app.Activity) {
                    ((android.app.Activity) ctx).getWindow().setSoftInputMode(
                            android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                                    | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
                }
                // 不能用 requestFocusFromTouch()：它会模拟一次触摸（坐标落在左上角），
                // 页面焦点会被抢到顶部链接上，输入框随即失焦，字就打不进去。
                final android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                        ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm == null) return;
                // 不能 restartInput：它会把 WebView 的输入连接重置，键盘能弹出来但打字进不去。
                imm.showSoftInput(web, 0);
                web.postDelayed(() -> {
                    try { imm.showSoftInput(web, 0); } catch (Exception ignored) { }
                }, 120);
                web.postDelayed(() -> {
                    try { imm.showSoftInput(web, android.view.inputmethod.InputMethodManager.SHOW_FORCED); } catch (Exception ignored) { }
                }, 320);
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "kb fail", e);
            }
        });
    }

    @JavascriptInterface
    public void hideKeyboard() {
        web.post(() -> {
            try {
                android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager)
                        ctx.getSystemService(android.content.Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(web.getWindowToken(), 0);
            } catch (Exception e) { }
        });
    }

    @JavascriptInterface
    public void http(final String id, final String url, final String headersJson) {
        android.util.Log.i("dafeizhu", "bridge enter " + id + " " + url);
        pool.execute(() -> {
            String payload;
            try {
                payload = fetch(url, headersJson);
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "http fail " + url, e);
                JSONObject o = new JSONObject();
                try {
                    o.put("status", 0);
                    o.put("text", "");
                    o.put("type", "");
                    o.put("err", String.valueOf(e.getMessage()));
                } catch (Exception ignored) {}
                payload = o.toString();
            }
            final String js = "window.__dfzHttpDone(" + JSONObject.quote(id) + "," + JSONObject.quote(payload) + ")";
            web.post(() -> web.evaluateJavascript(js, null));
        });
    }

    /** 抽屉/全屏这类要把画面让出来的时候，先把桌宠收起来。 */
    @JavascriptInterface
    public void petHide(final boolean on) {
        PetService.setHidden(on);
    }

    /** 视频房：本地流在 WebView 83 里不报 videoWidth，用原生从 mp4 读出来的宽高兜底。 */
    @JavascriptInterface
    public String hgVideoSize() {
        int[] wh = HgStream.lastSize();
        return wh[0] + "x" + wh[1];
    }

    /** 视频房：网页识别到画面方向后调这里，原生把全屏按钮文案换掉。 */
    @JavascriptInterface
    public void vodOrient(final String o) {
        web.post(() -> {
            if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).onVodOrient(o);
        });
    }

    /** 视频房：网页里那个全屏键也交给原生判断横竖。 */
    @JavascriptInterface
    public void vodFull(final boolean on) {
        web.post(() -> {
            if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).onVodFull(on);
        });
    }

    /** 手机 Agent：工具调用统一走这里，结果异步回到 window.__paDone。 */
    @JavascriptInterface
    public void pa(final String cid, final String method, final String argsJson) {
        PhoneAgent.call(web, ctx, cid, method, argsJson);
    }

    /** 手机 Agent 用：POST（模型接口基本都是 POST，GET 版 http 不够用）。 */
    @JavascriptInterface
    public void httpPost(final String id, final String url, final String headersJson, final String body) {
        android.util.Log.i("dafeizhu", "bridge post " + id + " " + url);
        pool.execute(() -> {
            String payload;
            try {
                payload = post(url, headersJson, body);
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "post fail " + url, e);
                JSONObject o = new JSONObject();
                try {
                    o.put("status", 0);
                    o.put("text", "");
                    o.put("type", "");
                    o.put("err", String.valueOf(e.getMessage()));
                } catch (Exception ignored) {}
                payload = o.toString();
            }
            final String js = "window.__dfzHttpDone(" + JSONObject.quote(id) + "," + JSONObject.quote(payload) + ")";
            web.post(() -> web.evaluateJavascript(js, null));
        });
    }

    static String post(String url, String headersJson, String body) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(10000);
            c.setReadTimeout(120000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            if (headersJson != null && headersJson.length() > 2) {
                JSONObject h = new JSONObject(headersJson);
                Iterator<String> it = h.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    String v = h.optString(k, "");
                    if (v != null && v.length() > 0) c.setRequestProperty(k, v);
                }
            }
            byte[] bytes = (body == null ? "" : body).getBytes("UTF-8");
            c.setFixedLengthStreamingMode(bytes.length);
            java.io.OutputStream os = c.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            android.util.Log.i("dafeizhu", "post " + code + " " + url);
            String enc = c.getContentEncoding();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) in = c.getErrorStream();
            if (in != null && enc != null && enc.toLowerCase().contains("gzip")) in = new GZIPInputStream(in);
            String text = in == null ? "" : readAll(in);
            JSONObject o = new JSONObject();
            o.put("status", code);
            o.put("text", text);
            o.put("type", String.valueOf(c.getContentType()));
            return o.toString();
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String fetch(String url, String headersJson) throws Exception {
        HttpURLConnection c = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(18000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36");
                c.setRequestProperty("Accept", "*/*");
                c.setRequestProperty("Accept-Encoding", "gzip");
                if (headersJson != null && headersJson.length() > 2) {
                    JSONObject h = new JSONObject(headersJson);
                    Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = h.optString(k, "");
                        if (v != null && v.length() > 0) c.setRequestProperty(k, v);
                    }
                }
                int code = c.getResponseCode();
                android.util.Log.i("dafeizhu", "http " + code + " " + url);
                String enc = c.getContentEncoding();
                InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
                if (in == null) in = c.getErrorStream();
                if (in != null && enc != null && enc.toLowerCase().contains("gzip")) {
                    in = new GZIPInputStream(in);
                }
                String text = in == null ? "" : readAll(in);
                JSONObject o = new JSONObject();
                o.put("status", code);
                o.put("text", text);
                o.put("type", String.valueOf(c.getContentType()));
                return o.toString();
            } catch (Exception e) {
                if (attempt == 1) throw e;
                try { Thread.sleep(400); } catch (InterruptedException ignored) {}
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return "{\"status\":0,\"text\":\"\",\"type\":\"\"}";
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }
}
