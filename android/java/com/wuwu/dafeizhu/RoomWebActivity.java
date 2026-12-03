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

    private static final String VOD_FS = "(function(){\nif(window.__vodFsCss)return;window.__vodFsCss=1;\nvar c='body.dfz-fs{overflow:hidden!important;background:#000!important}'\n+'body.dfz-fs #playerBox{position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;margin:0!important;z-index:2147482000!important;background:#000!important;border-radius:0!important;max-width:none!important}'\n+'body.dfz-fs #videoWrap{width:100vw!important;height:100vh!important;border-radius:0!important}'\n+'body.dfz-fs #video{width:100vw!important;height:100vh!important;object-fit:cover!important}'\n+'body.dfz-fs .v-head{opacity:0!important;pointer-events:none!important}'\n+'body.dfz-fs .v-ctrl{bottom:0!important}';\nvar st=document.createElement('style');st.textContent=c;document.head.appendChild(st);\n})();";

    private int topInset = 0;
    private int navInset = 0;

    private int sysRes(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? Math.round(getResources().getDimension(id)) : 0;
    }

    private static final String VOD_UI = "(function(){\nif(window.__vodUi2)return;window.__vodUi2=1;\nvar RATES=[0.75,1,1.25,1.5,1.75,2];\nvar panel=null, hit=null;\nfunction sel(){return document.getElementById('vRate');}\nfunction curRate(){var s=sel();return s?(Number(s.value)||1):1;}\nfunction label(r){return r===1?'1×':r+'×';}\nfunction close(){if(panel){panel.remove();panel=null;document.removeEventListener('click',outside,true);}}\nfunction outside(e){if(panel&&!panel.contains(e.target))close();}\nfunction apply(r){\nvar s=sel();if(!s)return;\ns.value=String(r);\ntry{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}\n}\nfunction open(){\nif(panel){close();return;}\nvar s=sel();if(!s)return;\nvar rect=s.getBoundingClientRect();\npanel=document.createElement('div');\npanel.style.cssText='position:fixed;z-index:2147483000;background:#141810;border:1px solid rgba(239,233,221,.2);border-radius:14px;padding:6px;display:flex;flex-direction:column;gap:2px;box-shadow:0 14px 36px rgba(0,0,0,.65);';\npanel.style.left=Math.max(10,Math.min(rect.left-24,window.innerWidth-110))+'px';\npanel.style.top=Math.max(10,rect.top-RATES.length*42-14)+'px';\nRATES.forEach(function(r){\nvar x=document.createElement('button');\nx.textContent=label(r);\nx.style.cssText='all:unset;padding:9px 22px;border-radius:9px;font-size:14px;text-align:center;min-width:62px;color:#efe9dd;'+(Math.abs(r-curRate())<0.001?'background:rgba(240,100,47,.92);color:#fff;':'');\nx.addEventListener('click',function(e){e.stopPropagation();apply(r);close();});\npanel.appendChild(x);\n});\ndocument.body.appendChild(panel);\nsetTimeout(function(){document.addEventListener('click',outside,true);},30);\n}\nfunction sync(){\nvar s=sel();if(!s)return;\nif(s.style.visibility!=='hidden')s.style.visibility='hidden';\nvar r=s.getBoundingClientRect();\nif(!hit){\nhit=document.createElement('div');\nhit.style.cssText='position:fixed;z-index:2147482600;background:transparent;';\nhit.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();open();},true);\ndocument.body.appendChild(hit);\n}\nif(r.width<6||r.height<6){hit.style.display='none';return;}\nhit.style.display='block';\nhit.style.left=(r.left-6)+'px';hit.style.top=(r.top-6)+'px';\nhit.style.width=(r.width+12)+'px';hit.style.height=(r.height+12)+'px';\n}\nvar f=document.getElementById('vFull');\nif(f&&!f.__dfzFs){f.__dfzFs=1;f.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();try{window.DFZ.setLandscape(true);}catch(x){}},true);}\nsync();\nsetInterval(sync,250);\n})();";

    private static final String LEGACY_CSS = "(function(){\nif(window.__legacyCss)return;window.__legacyCss=1;\nvar css='#player{top:0!important;left:0!important;right:0!important;bottom:0!important;height:100%!important}'\n+'.p-bg{top:-46px!important;left:-46px!important;right:-46px!important;bottom:-46px!important}'\n+'.hero-bg{top:-52px!important;left:-52px!important;right:-52px!important;bottom:-52px!important}'\n+'.hero-veil,.detail-bg,.detail-veil,.p-veil,.sheet-mask{top:0!important;left:0!important;right:0!important;bottom:0!important}'\n+'.disc::after{top:14%!important;left:14%!important;right:14%!important;bottom:14%!important}';\nvar st=document.createElement('style');st.textContent=css;document.head.appendChild(st);\n})();";

    private static final String KBFIX = "document.addEventListener('focusin',function(e){\nvar t=e.target;\nif(!t)return;\nif(t.tagName==='TEXTAREA'||t.isContentEditable){\nsetTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},120);setTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},400);\nreturn;\n}\nif(t.tagName==='INPUT'){\nvar ty=(t.getAttribute('type')||'text').toLowerCase();\nif(['text','search','tel','url','email','password','number'].indexOf(ty)<0)return;\nsetTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},120);setTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},400);\n}\n},true);";

    private static final String SWIPE = "(function(){\nif(window.__swipeFix)return;window.__swipeFix=1;\nvar sx=0,sy=0,st=0,n=0;\ndocument.addEventListener('touchstart',function(e){\nif(e.touches.length!==1){n=0;return;}\nn=1;var t=e.touches[0];sx=t.clientX;sy=t.clientY;st=Date.now();\n},true);\ndocument.addEventListener('touchend',function(e){\nif(!n)return;n=0;\ntry{\nvar t=e.changedTouches[0];\nvar dx=t.clientX-sx,dy=t.clientY-sy;\nif(Math.abs(dx)<70)return;\nif(Math.abs(dx)<Math.abs(dy)*1.5)return;\nif(Date.now()-st>1200)return;\nvar stg=document.getElementById('pStage');\nif(!stg)return;\nvar rr=stg.getBoundingClientRect();\nif(rr.height<120)return;\nvar pane=dx<0?'lyrics':'disc';\nvar tab=document.querySelector('.p-tab[data-pane=\"'+pane+'\"]');\nif(tab){tab.click();console.log('SWIPE '+pane);}\n}catch(x){console.log('SWERR '+x);}\n},true);\n})();";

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
        int bg = Color.parseColor("#F7F3EC");
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(bg);
        web = new WebView(this);
        web.setBackgroundColor(bg);
        topInset = sysRes("status_bar_height");
        navInset = sysRes("navigation_bar_height");
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        int vis = android.view.View.SYSTEM_UI_FLAG_VISIBLE
                | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            vis |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(true);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        web.setLongClickable(false);
        web.setOnLongClickListener(v -> true);
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                s.setAlgorithmicDarkeningAllowed(false);
            } else if (android.os.Build.VERSION.SDK_INT >= 29) {
                s.setForceDark(WebSettings.FORCE_DARK_OFF);
            }
        } catch (Throwable ignored) {}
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
                // TAPFIX 已停用：div 点击本身正常，转发会造成双触发
                v.evaluateJavascript(SWIPE, null);
                v.evaluateJavascript(KBFIX, null);
                // 视频房倍速/全屏改由原生悬浮控件处理
                if ("vod".equals(room)) {
                    v.evaluateJavascript(VOD_FS, null);
                }
                if ("music".equals(room)) {
                    v.evaluateJavascript(LEGACY_CSS, null);
                    v.evaluateJavascript("(function(){if(window.__openFix)return;window.__openFix=1;document.addEventListener('click',function(e){var el=e.target&&e.target.closest?e.target.closest('[data-act=\"play-row\"],[data-act=\"play-list-all\"],[data-act=\"hero-play\"]'):null;if(!el)return;setTimeout(function(){try{var p=document.getElementById('player');if(p&&!p.classList.contains('open')&&typeof openPlayer==='function')openPlayer();}catch(x){}},900);},true);})()", null);
                }
                v.evaluateJavascript("(function(){return typeof window.__musicApi + '|' + typeof window.__vodApi + '|' + typeof window.__magnetApi + '|' + typeof window.DFZ + '|http:' + (window.DFZ && typeof window.DFZ.http)})()", value -> android.util.Log.i("dafeizhu", "probe " + value));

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
        web.setFocusable(true);
        web.setFocusableInTouchMode(true);
        web.setOnApplyWindowInsetsListener((v, insets) -> {
            int ime = 0;
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                ime = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            } else {
                ime = Math.max(0, insets.getSystemWindowInsetBottom());
            }
            // 交给 adjustResize 自己压缩窗口；这里再补 padding 会触发重排，
            // 重排会让 WebView 的输入编辑器重连，IME 已打出的字就丢了。
            return insets;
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
        if (path.startsWith("/api-proxy")) {
            String m = u.getQueryParameter("m");
            String b = b64uDecode(u.getQueryParameter("d"));
            String ck = u.getQueryParameter("hc");
            return proxyText(b64uDecode(u.getQueryParameter("u")), m, b, ck);
        }
        if (path.startsWith("/proxy")) {
            String target = b64uDecode(u.getQueryParameter("u"));
            return proxyStream(target, null);
        }
        String assetPath;
        if (path.equals("/") || path.isEmpty() || path.equals("/index.html")) {
            assetPath = "home/index.html";
        } else {
            assetPath = path.substring(1);
        }
        android.util.Log.i("dafeizhu", "asset " + assetPath);
        try {
            InputStream in = getAssets().open(assetPath);
            WebResourceResponse rr = new WebResourceResponse(mime(assetPath), "utf-8", in);
            java.util.HashMap<String, String> hd = new java.util.HashMap<>();
            hd.put("Cache-Control", "no-store, must-revalidate");
            hd.put("Pragma", "no-cache");
            rr.setResponseHeaders(hd);
            return rr;
        } catch (Exception e) {
            android.util.Log.e("dafeizhu", "asset miss " + assetPath);
            return new WebResourceResponse("text/plain", "utf-8", new ByteArrayInputStream("404".getBytes()));
        }
    }

    /** JSON/HTML 文本代理：给网页 fetch 用，绕开 CORS 与 JS 原生桥。 */
    private WebResourceResponse proxyText(String target, String method, String body, String cookie) {
        if (target == null || !(target.startsWith("http://") || target.startsWith("https://"))) {
            return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream("{\"status\":0}".getBytes()));
        }
        try {
            String cur = target;
            int code = 0;
            java.net.HttpURLConnection c = null;
            for (int hop = 0; hop < 4; hop++) {
                c = (java.net.HttpURLConnection) new java.net.URL(cur).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(18000);
                c.setInstanceFollowRedirects(false);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36");
                c.setRequestProperty("Accept", "application/json,text/html,*/*");
                if (target.contains("kuwo.cn")) {
                    c.setRequestProperty("Referer", "http://www.kuwo.cn/");
                    c.setRequestProperty("Cookie", "kw_id=lingting-web");
                }
                boolean isPost = "POST".equalsIgnoreCase(method) && hop == 0;
                if (isPost) {
                    c.setRequestMethod("POST");
                    c.setDoOutput(true);
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                    if (cookie != null && cookie.length() > 0) c.setRequestProperty("Cookie", cookie);
                    java.io.OutputStream os = c.getOutputStream();
                    os.write((body == null ? "" : body).getBytes("UTF-8"));
                    os.flush();
                    os.close();
                } else if (cookie != null && cookie.length() > 0) {
                    c.setRequestProperty("Cookie", cookie);
                }
                code = c.getResponseCode();
                if (code >= 300 && code < 400) {
                    String loc = c.getHeaderField("Location");
                    if (loc == null || loc.length() == 0) break;
                    if (loc.startsWith("/")) {
                        java.net.URL base = new java.net.URL(cur);
                        cur = base.getProtocol() + "://" + base.getHost() + (base.getPort() > 0 ? ":" + base.getPort() : "") + loc;
                    } else {
                        cur = loc;
                    }
                    continue;
                }
                break;
            }
            java.io.InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) in = c.getErrorStream();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            if (in != null) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
            }
            byte[] raw = bo.toByteArray();
            String cs = detectCharset(c, raw);
            if (!"utf-8".equalsIgnoreCase(cs)) {
                try { raw = new String(raw, cs).getBytes("UTF-8"); } catch (Exception ig) { }
            }
            WebResourceResponse r = new WebResourceResponse("text/plain", "utf-8",
                    new java.io.ByteArrayInputStream(raw));
            java.util.HashMap<String, String> h = new java.util.HashMap<>();
            h.put("Access-Control-Allow-Origin", "*");
            h.put("Cache-Control", "no-store");
            r.setResponseHeaders(h);
            r.setStatusCodeAndReasonPhrase(code, "OK");
            android.util.Log.i("dafeizhu", "apiproxy " + code + " " + target);
            return r;
        } catch (Exception e) {
            android.util.Log.e("dafeizhu", "apiproxy fail " + target, e);
            return new WebResourceResponse("text/plain", "utf-8", new java.io.ByteArrayInputStream("{\"status\":0}".getBytes()));
        }
    }

    /** 老书站大量 GBK/GB2312：先看响应头，再扫 HTML meta，最后默认 UTF-8。 */
    private String detectCharset(java.net.HttpURLConnection c, byte[] raw) {
        try {
            String ct = c.getContentType();
            if (ct != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("charset\\s*=\\s*[\"']?([\\w-]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(ct);
                if (m.find()) return normCs(m.group(1));
            }
            int n = Math.min(raw.length, 4096);
            String head = new String(raw, 0, n, "ISO-8859-1");
            java.util.regex.Matcher m2 = java.util.regex.Pattern
                    .compile("charset\\s*=\\s*[\"']?([\\w-]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(head);
            if (m2.find()) return normCs(m2.group(1));
        } catch (Exception e) { }
        return "utf-8";
    }

    private String normCs(String cs) {
        String s2 = cs == null ? "utf-8" : cs.trim().toLowerCase();
        if (s2.isEmpty() || "utf8".equals(s2)) return "utf-8";
        if ("gbk".equals(s2) || "gb2312".equals(s2) || "gb-2312".equals(s2) || "gb18030".equals(s2)) return "GBK";
        if ("big5".equals(s2) || "big-5".equals(s2)) return "BIG5";
        return s2;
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

    /** 视频房原生悬浮控件：倍速 + 横屏全屏（网页里的 select / requestFullscreen 在 WebView 里不可靠） */
    private void buildVodControls(FrameLayout root) {
        final android.widget.TextView rateBtn = new android.widget.TextView(this);
        rateBtn.setText("倍速");
        rateBtn.setTextSize(14);
        rateBtn.setTextColor(0xFFEFE9DD);
        rateBtn.setGravity(android.view.Gravity.CENTER);
        rateBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        rateBtn.setBackground(pill(0xD9141810));

        android.widget.TextView fsBtn = new android.widget.TextView(this);
        fsBtn.setText("全屏");
        fsBtn.setTextSize(14);
        fsBtn.setTextColor(0xFFEFE9DD);
        fsBtn.setGravity(android.view.Gravity.CENTER);
        fsBtn.setPadding(dp(12), dp(7), dp(12), dp(7));
        fsBtn.setBackground(pill(0xD9141810));

        android.widget.LinearLayout bar = new android.widget.LinearLayout(this);
        bar.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        android.widget.LinearLayout.LayoutParams lp1 = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.rightMargin = dp(8);
        bar.addView(rateBtn, lp1);
        bar.addView(fsBtn, new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        lp.gravity = android.view.Gravity.TOP | android.view.Gravity.END;
        lp.topMargin = dp(112);
        lp.rightMargin = dp(12);
        root.addView(bar, lp);

        rateBtn.setOnClickListener(v -> {
            final String[] names = {"0.75×", "1×", "1.25×", "1.5×", "1.75×", "2×"};
            final float[] vals = {0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
            new android.app.AlertDialog.Builder(this)
                    .setTitle("播放倍速")
                    .setItems(names, (d, w) -> {
                        float v2 = vals[w];
                        web.evaluateJavascript("(function(){var s=document.getElementById('vRate');if(!s)return;"
                                + "s.value='" + v2 + "';"
                                + "try{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}"
                                + "var v=document.querySelector('video');if(v)v.playbackRate=" + v2 + ";"
                                + "})()", null);
                    })
                    .show();
        });

        fsBtn.setOnClickListener(v -> {
            if (getRequestedOrientation() == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                web.evaluateJavascript("document.body.classList.remove('dfz-fs');document.body.classList.remove('is-fullscreen');if(window.__dfzSyncFs)window.__dfzSyncFs(false);", null);
                getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
            } else {
                setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                web.evaluateJavascript("document.body.classList.add('dfz-fs')", null);
                getWindow().getDecorView().setSystemUiVisibility(
                        android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                                | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                                | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                                | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
            }
        });
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private android.graphics.drawable.Drawable pill(int color) {
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(18));
        g.setStroke(dp(1), 0x33EFE9DD);
        return g;
    }

    @Override
    public void onBackPressed() {
        if (getRequestedOrientation() == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
                || getRequestedOrientation() == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            if (web != null) web.evaluateJavascript("document.body.classList.remove('dfz-fs');document.body.classList.remove('is-fullscreen');if(window.__dfzSyncFs)window.__dfzSyncFs(false);", null);
            getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
            return;
        }
        if (web != null) {
            // 先让网页按层级处理（播放页 → 上一级），网页说没有可退的才真的退出到客厅。
            web.evaluateJavascript("(function(){try{return (window.__dfzBack&&window.__dfzBack())?'1':'0';}catch(e){return '0';}})()",
                v -> { if (!"\"1\"".equals(v)) runOnUiThread(this::closeRoom); });
            return;
        }
        closeRoom();
    }

    private void closeRoom() {
        // 房间页边缘返回：先回客厅，客厅里再返回才真的退出 App
        if (web != null) {
            String u = web.getUrl();
            if (u != null && u.startsWith("https://app.local") && !u.equals("https://app.local/")) {
                web.loadUrl("https://app.local/");
                return;
            }
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        // 旋转后系统栏状态会被重置，横屏沉浸式要重新贴一次，否则上下留黑边
        boolean land = getRequestedOrientation() == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                || getRequestedOrientation() == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
        final int[] flags = land
                ? new int[]{android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION}
                : new int[]{android.view.View.SYSTEM_UI_FLAG_VISIBLE
                    | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | (android.os.Build.VERSION.SDK_INT >= 26 ? android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0)};
        if (land) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                getWindow().setAttributes(getWindow().getAttributes());
            }
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
        }
        getWindow().getDecorView().setSystemUiVisibility(flags[0]);
        getWindow().getDecorView().postDelayed(() -> {
            getWindow().getDecorView().setSystemUiVisibility(flags[0]);
            if (web != null) web.evaluateJavascript(
                "setTimeout(function(){var h=window.innerHeight;document.documentElement.style.setProperty('--dfz-vh', h+'px');},60)", null);
        }, 260);
        getWindow().getDecorView().postDelayed(() -> getWindow().getDecorView().setSystemUiVisibility(flags[0]), 700);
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
