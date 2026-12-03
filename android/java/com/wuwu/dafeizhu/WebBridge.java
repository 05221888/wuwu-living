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
