package com.wuwu.dafeizhu;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLDecoder;

/** 网页房间：音乐 / 视频 / 磁力，直接用电脑端那套页面，数据靠 WebBridge 走原生。 */
public class RoomWebActivity extends Activity {
    private static final String TAPFIX = "(function(){\nif(window.__tapFix)return;window.__tapFix=1;\nvar sel='.item,.room-row,.song,.track,.ep,.ep-item,.card,.list-row,.result,[data-href]';\nvar sx=0,sy=0,st=0,el=null;\ndocument.addEventListener('touchstart',function(e){var t=e.touches[0];sx=t.clientX;sy=t.clientY;st=Date.now();el=e.target;console.log('TS '+(el.className||el.tagName));},true);\ndocument.addEventListener('click',function(){window.__lastClick=Date.now();},true);\ndocument.addEventListener('touchend',function(e){\nvar t=e.changedTouches[0];\nif(!el)return;\nconsole.log('TE dx='+Math.abs(t.clientX-sx)+' dy='+Math.abs(t.clientY-sy)+' t='+(Date.now()-st));\nif(Math.abs(t.clientX-sx)>12||Math.abs(t.clientY-sy)>12||Date.now()-st>900)return;\nvar hit=el,target=null;\nwhile(hit&&hit!==document.body){\nvar tag=hit.tagName;\nif(tag==='INPUT'||tag==='TEXTAREA'||tag==='SELECT'||tag==='A'||tag==='VIDEO'||tag==='AUDIO')return;\nif(hit.classList&&hit.classList.length&&hit.matches(sel)){target=hit;break;}\nhit=hit.parentElement;\n}\nif(!target)return;\nsetTimeout(function(){\nif(window.__lastClick&&Date.now()-window.__lastClick<600)return;\nconsole.log('CLK '+(target.className||''));\ntry{target.click();}catch(x){}\n},280);\n},true);\n})();";

    private WebView web;
    private String room = "home";

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        System.setProperty("java.net.preferIPv4Stack", "true");
        if (getIntent() != null && getIntent().getStringExtra("room") != null) {
            room = getIntent().getStringExtra("room");
        }
        boolean light = "home".equals(room);
        int bg = Color.parseColor(light ? "#F3EEE4" : "#0B0B0F");
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        web = new WebView(this);
        web.setBackgroundColor(bg);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);
        web.addJavascriptInterface(new WebBridge(web), "DFZ");
        web.setWebChromeClient(new android.webkit.WebChromeClient() {
            @Override
            public boolean onConsoleMessage(android.webkit.ConsoleMessage m) {
                android.util.Log.i("dafeizhu", "console " + m.message() + " @" + m.lineNumber());
                return true;
            }
        });
        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView v, String url) {
                v.evaluateJavascript(TAPFIX, null);
                v.evaluateJavascript("(function(){return typeof window.__musicApi + '|' + typeof window.__vodApi + '|' + typeof window.__magnetApi + '|' + typeof window.DFZ})()", value -> android.util.Log.i("dafeizhu", "probe " + value));
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {
                return intercept(req.getUrl());
            }

            @Override
            @SuppressWarnings("deprecation")
            public WebResourceResponse shouldInterceptRequest(WebView v, String url) {
                return intercept(Uri.parse(url));
            }
        });
        root.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
        Ui.fitSystemBars(root, 0, 0, 0, 0, false);
        Ui.lightBars(this);
        String extraQ = getIntent() != null ? getIntent().getStringExtra("q") : null;
        String startUrl = "home".equals(room) ? "https://app.local/" : "https://app.local/" + room + "/index.html";
        if (extraQ != null) startUrl += "?q=" + Uri.encode(extraQ);
        web.loadUrl(startUrl);
    }

    private WebResourceResponse intercept(Uri u) {
        if (u == null) return null;
        String host = u.getHost() == null ? "" : u.getHost();
        if (!"app.local".equals(host)) return null;
        String path = u.getPath() == null ? "/" : u.getPath();
        if (path.startsWith("/api/img")) {
            String src = u.getQueryParameter("src");
            if (src == null && u.getQueryParameter("u") != null) src = b64uDecode(u.getQueryParameter("u"));
            return proxyImage(src);
        }
        if (path.startsWith("/proxy")) {
            String target = b64uDecode(u.getQueryParameter("u"));
            return proxyStream(target, null);
        }
        String assetPath;
        if (path.equals("/") || path.isEmpty()) {
            assetPath = "home/index.html";
        } else {
            assetPath = path.substring(1);
        }
        android.util.Log.i("dafeizhu", "asset " + assetPath);
        try {
            InputStream in = getAssets().open(assetPath);
            return new WebResourceResponse(mime(assetPath), "utf-8", in);
        } catch (Exception e) {
            android.util.Log.e("dafeizhu", "asset miss " + assetPath);
            return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("404".getBytes()));
        }
    }

    private static String mime(String p) {
        if (p.endsWith(".html")) return "text/html";
        if (p.endsWith(".js")) return "application/javascript";
        if (p.endsWith(".css")) return "text/css";
        if (p.endsWith(".png")) return "image/png";
        if (p.endsWith(".jpg") || p.endsWith(".jpeg")) return "image/jpeg";
        if (p.endsWith(".svg")) return "image/svg+xml";
        if (p.endsWith(".json")) return "application/json";
        if (p.endsWith(".woff2")) return "font/woff2";
        return "application/octet-stream";
    }

    /** 酷我/网易云图片在本机 https 下会挂起，统一用原生代理取。 */
    static String b64uDecode(String s) {
        if (s == null) return null;
        try {
            String t = s.replace('-', '+').replace('_', '/');
            int pad = (4 - t.length() % 4) % 4;
            for (int i = 0; i < pad; i++) t += "=";
            return new String(android.util.Base64.decode(t, android.util.Base64.DEFAULT), "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    /** m3u8 与分片：原样转发；m3u8 里的相对地址改写成 /proxy 链接。 */
    private WebResourceResponse proxyStream(String target, String referer) {
        if (target == null || !(target.startsWith("http://") || target.startsWith("https://"))) return null;
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(target).openConnection();
            c.setConnectTimeout(9000);
            c.setReadTimeout(20000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36");
            c.setRequestProperty("Accept", "*/*");
            if (referer != null) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return null;
            String ct = c.getContentType();
            if (ct == null) ct = "application/octet-stream";
            boolean isPlaylist = ct.contains("mpegurl") || target.contains(".m3u8");
            if (isPlaylist) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                String text = new String(bo.toByteArray(), "UTF-8");
                StringBuilder sb = new StringBuilder();
                Uri base = Uri.parse(target);
                String origin = base.getScheme() + "://" + base.getHost() + (base.getPort() > 0 ? ":" + base.getPort() : "");
                String dir = target.substring(0, target.lastIndexOf('/') + 1);
                for (String line : text.split("\n")) {
                    String t = line.trim();
                    if (t.length() == 0 || t.startsWith("#")) { sb.append(line).append("\n"); continue; }
                    String abs = t.startsWith("http") ? t : (t.startsWith("/") ? origin + t : dir + t);
                    sb.append("/proxy?u=").append(b64uEncode(abs)).append("\n");
                }
                return new WebResourceResponse("application/vnd.apple.mpegurl", "utf-8",
                        new ByteArrayInputStream(sb.toString().getBytes("UTF-8")));
            }
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new WebResourceResponse(ct, null, new ByteArrayInputStream(bo.toByteArray()));
        } catch (Exception e) {
            android.util.Log.e("dafeizhu", "proxy fail " + target, e);
            return null;
        }
    }

    static String b64uEncode(String s) {
        try {
            return android.util.Base64.encodeToString(s.getBytes("UTF-8"),
                    android.util.Base64.URL_SAFE | android.util.Base64.NO_WRAP | android.util.Base64.NO_PADDING);
        } catch (Exception e) {
            return "";
        }
    }

    private WebResourceResponse proxyImage(String src) {
        try {
            if (src == null) return null;
            String full = URLDecoder.decode(src, "UTF-8");
            Uri u = Uri.parse(full);
            String h = u.getHost() == null ? "" : u.getHost();
            if (h.isEmpty()) return null;
            HttpURLConnection c = (HttpURLConnection) new URL(full).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15)");
            c.setRequestProperty("Referer", "https://" + h + "/");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code >= 400) return null;
            byte[] data = new byte[0];
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            InputStream in = c.getInputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            data = bo.toByteArray();
            String type = c.getContentType();
            if (type == null || !type.startsWith("image/")) type = "image/jpeg";
            return new WebResourceResponse(type, null, new ByteArrayInputStream(data));
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    public static void open(Activity from, String room) {
        Intent i = new Intent(from, RoomWebActivity.class);
        i.putExtra("room", room);
        from.startActivity(i);
    }
}
