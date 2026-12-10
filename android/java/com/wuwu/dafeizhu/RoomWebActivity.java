package com.wuwu.dafeizhu;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.net.Uri;
import android.util.LruCache;
import android.view.Gravity;
import android.view.Surface;
import android.view.TextureView;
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
    static final String ACTION_ROOM_DSH = "com.wuwu.dafeizhu.action.ROOM_DSH";

    /** 封面图内存缓存：同一条剧来回滑、开详情、回首页不再重新下载解码。 */
    private static final LruCache<String, byte[][]> IMG_CACHE = new LruCache<String, byte[][]>(28 * 1024 * 1024) {
        @Override protected int sizeOf(String k, byte[][] v) {
            return (v != null && v.length > 0 && v[0] != null) ? v[0].length : 0;
        }
    };
    private static final String TAPFIX = "(function(){\nif(window.__tapFix)return;window.__tapFix=1;\nvar sel='.item,.room-row,.song,.track,.ep,.ep-item,.card,.list-row,.result,[data-href]';\nvar sx=0,sy=0,st=0,el=null;\ndocument.addEventListener('touchstart',function(e){var t=e.touches[0];sx=t.clientX;sy=t.clientY;st=Date.now();el=e.target;console.log('TS '+(el.className||el.tagName));},true);\ndocument.addEventListener('click',function(){window.__lastClick=Date.now();},true);\ndocument.addEventListener('touchend',function(e){\nvar t=e.changedTouches[0];\nif(!el)return;\nconsole.log('TE dx='+Math.abs(t.clientX-sx)+' dy='+Math.abs(t.clientY-sy)+' t='+(Date.now()-st));\nif(Math.abs(t.clientX-sx)>12||Math.abs(t.clientY-sy)>12||Date.now()-st>900)return;\nvar hit=el,target=null;\nwhile(hit&&hit!==document.body){\nvar tag=hit.tagName;\nif(tag==='INPUT'||tag==='TEXTAREA'||tag==='SELECT'||tag==='A'||tag==='VIDEO'||tag==='AUDIO')return;\nif(hit.classList&&hit.classList.length&&hit.matches(sel)){target=hit;break;}\nhit=hit.parentElement;\n}\nif(!target)return;\nsetTimeout(function(){\nif(window.__lastClick&&Date.now()-window.__lastClick<600)return;\nconsole.log('CLK '+(target.className||''));\ntry{target.click();}catch(x){}\n},280);\n},true);\n})();";

    private static final String VOD_FS = "(function(){\nif(window.__vodFsCss)return;window.__vodFsCss=1;\nvar c='body.dfz-fs{overflow:hidden!important;background:#000!important}'\n+'body.dfz-fs #playerBox{position:fixed!important;left:0!important;top:0!important;right:0!important;bottom:0!important;margin:0!important;z-index:2147482000!important;background:#000!important;border-radius:0!important;max-width:none!important}'\n+'body.dfz-fs #videoWrap{width:100vw!important;height:100vh!important;border-radius:0!important}'\n+'body.dfz-fs #video{width:100vw!important;height:100vh!important;object-fit:cover!important}'\n+'body.dfz-fs.is-video-vertical #video{object-fit:contain!important;background:#000!important}'\n+'body.dfz-fs .v-head{opacity:0!important;pointer-events:none!important}'\n+'body.dfz-fs .v-ctrl{bottom:0!important}';\nvar st=document.createElement('style');st.textContent=c;document.head.appendChild(st);\n})();";

    private int topInset = 0;
    private int navInset = 0;

    private int sysRes(String name) {
        int id = getResources().getIdentifier(name, "dimen", "android");
        return id > 0 ? Math.round(getResources().getDimension(id)) : 0;
    }

    private static final String VOD_UI = "(function(){\nif(window.__vodUi2)return;window.__vodUi2=1;\nvar RATES=[0.75,1,1.25,1.5,1.75,2,2.5,3,4,5,6];\nvar panel=null, hit=null;\nfunction sel(){return document.getElementById('vRate');}\nfunction curRate(){var s=sel();return s?(Number(s.value)||1):1;}\nfunction label(r){return r===1?'1×':r+'×';}\nfunction close(){if(panel){panel.remove();panel=null;document.removeEventListener('click',outside,true);}}\nfunction outside(e){if(panel&&!panel.contains(e.target))close();}\nfunction apply(r){\nvar s=sel();if(!s)return;\ns.value=String(r);\ntry{s.dispatchEvent(new Event('change',{bubbles:true}));}catch(e){}\n}\nfunction open(){\nif(panel){close();return;}\nvar s=sel();if(!s)return;\nvar rect=s.getBoundingClientRect();\npanel=document.createElement('div');\npanel.style.cssText='position:fixed;z-index:2147483000;background:#141810;border:1px solid rgba(239,233,221,.2);border-radius:14px;padding:6px;display:flex;flex-direction:column;gap:2px;box-shadow:0 14px 36px rgba(0,0,0,.65);';\npanel.style.left=Math.max(10,Math.min(rect.left-24,window.innerWidth-110))+'px';\npanel.style.top=Math.max(10,rect.top-RATES.length*42-14)+'px';\nRATES.forEach(function(r){\nvar x=document.createElement('button');\nx.textContent=label(r);\nx.style.cssText='all:unset;padding:9px 22px;border-radius:9px;font-size:14px;text-align:center;min-width:62px;color:#efe9dd;'+(Math.abs(r-curRate())<0.001?'background:rgba(240,100,47,.92);color:#fff;':'');\nx.addEventListener('click',function(e){e.stopPropagation();apply(r);close();});\npanel.appendChild(x);\n});\ndocument.body.appendChild(panel);\nsetTimeout(function(){document.addEventListener('click',outside,true);},30);\n}\nfunction sync(){\nvar s=sel();if(!s)return;\nif(s.style.visibility!=='hidden')s.style.visibility='hidden';\nvar r=s.getBoundingClientRect();\nif(!hit){\nhit=document.createElement('div');\nhit.style.cssText='position:fixed;z-index:2147482600;background:transparent;';\nhit.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();open();},true);\ndocument.body.appendChild(hit);\n}\nif(r.width<6||r.height<6){hit.style.display='none';return;}\nhit.style.display='block';\nhit.style.left=(r.left-6)+'px';hit.style.top=(r.top-6)+'px';\nhit.style.width=(r.width+12)+'px';hit.style.height=(r.height+12)+'px';\n}\nvar f=document.getElementById('vFull');\nif(f&&!f.__dfzFs){f.__dfzFs=1;f.addEventListener('click',function(e){e.preventDefault();e.stopPropagation();try{window.DFZ.setLandscape(true);}catch(x){}},true);}\nsync();\nsetInterval(sync,250);\n})();";

    private static final String LEGACY_CSS = "(function(){\nif(window.__legacyCss)return;window.__legacyCss=1;\nvar css='#player{top:0!important;left:0!important;right:0!important;bottom:0!important;height:100%!important}'\n+'.p-bg{top:-46px!important;left:-46px!important;right:-46px!important;bottom:-46px!important}'\n+'.hero-bg{top:-52px!important;left:-52px!important;right:-52px!important;bottom:-52px!important}'\n+'.hero-veil,.detail-bg,.detail-veil,.p-veil,.sheet-mask{top:0!important;left:0!important;right:0!important;bottom:0!important}'\n+'.disc::after{top:14%!important;left:14%!important;right:14%!important;bottom:14%!important}';\nvar st=document.createElement('style');st.textContent=css;document.head.appendChild(st);\n})();";

    private static final String KBFIX = "document.addEventListener('focusin',function(e){\nvar t=e.target;\nif(!t)return;\nif(t.tagName==='TEXTAREA'||t.isContentEditable){\nsetTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},120);setTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},400);\nreturn;\n}\nif(t.tagName==='INPUT'){\nvar ty=(t.getAttribute('type')||'text').toLowerCase();\nif(['text','search','tel','url','email','password','number'].indexOf(ty)<0)return;\nsetTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},120);setTimeout(function(){try{window.DFZ.showKeyboard();}catch(x){}},400);\n}\n},true);";

    private static final String SWIPE = "(function(){\nif(window.__swipeFix)return;window.__swipeFix=1;\nvar sx=0,sy=0,st=0,n=0;\ndocument.addEventListener('touchstart',function(e){\nif(e.touches.length!==1){n=0;return;}\nn=1;var t=e.touches[0];sx=t.clientX;sy=t.clientY;st=Date.now();\n},true);\ndocument.addEventListener('touchend',function(e){\nif(!n)return;n=0;\ntry{\nvar t=e.changedTouches[0];\nvar dx=t.clientX-sx,dy=t.clientY-sy;\nif(Math.abs(dx)<70)return;\nif(Math.abs(dx)<Math.abs(dy)*1.5)return;\nif(Date.now()-st>1200)return;\nvar stg=document.getElementById('pStage');\nif(!stg)return;\nvar rr=stg.getBoundingClientRect();\nif(rr.height<120)return;\nvar pane=dx<0?'lyrics':'disc';\nvar tab=document.querySelector('.p-tab[data-pane=\"'+pane+'\"]');\nif(tab){tab.click();console.log('SWIPE '+pane);}\n}catch(x){console.log('SWERR '+x);}\n},true);\n})();";

    private WebView web;
    /** 首页内嵌预览：WebView 的 <video> 解不了 HEVC，用原生 TextureView 压在首屏视频区上。 */
    private TextureView homeVideo;
    private MediaPlayer homeVideoMp;
    private Surface homeVideoSurface;
    private int homeVideoW = 0;
    private int homeVideoH = 0;
    private volatile boolean homeVideoVisible = false;
    private volatile boolean homeVideoMuted = true;
    private volatile String homeVideoUrl = "";
    /** 原生播放器（HEVC 全屏）换集时要回到网页调 playEpisode，所以留一个静态引用。 */
    private static java.lang.ref.WeakReference<WebView> WEB = null;

    /** 原生播放器压在上面时，把网页那边的定时器/网络解冻，刷剧才备得动下一集 */
    public static void thaw() {
        try {
            WebView w = WEB == null ? null : WEB.get();
            if (w == null) return;
            w.resumeTimers();
            w.onResume();
        } catch (Throwable ignored) { }
    }

    /** 原生层跑一段页面 JS（换集、回传状态都靠它）。 */
    public static void js(final String code) {
        final WebView w = WEB == null ? null : WEB.get();
        if (w == null) return;
        w.post(new Runnable() {
            public void run() {
                try { w.evaluateJavascript(code, null); } catch (Throwable ignored) { }
            }
        });
    }

    private String room = "home";
    /** 根容器：DSH 房间要在所有页面之上挂一枚「回客厅」的小胶囊。 */
    private FrameLayout shell;
    private android.widget.TextView dshHome;
    /** 给灵动岛/通知判断「人是不是正在 DSH 页面里」。 */
    static volatile String roomNow = "home";
    static volatile boolean fgNow = false;

    static boolean isDshForeground() { return fgNow && "dsh".equals(roomNow); }
    /** 屏幕方向：auto 跟随系统「自动旋转」/ portrait 锁定竖屏 / landscape 锁定横屏 */
    private String orientMode = "auto";
    /** 视频房全屏是临时接管方向，退出时要还给「跟随系统」而不是死锁竖屏 */
    private boolean fsForcedOrient = false;
    /** 视频房：当前是否处于全屏（横屏或竖屏都算），返回键要用 */
    private boolean vodFs = false;
    /** 视频房：网页识别出来的画面方向 v/h/sq */
    private String vodOrient = "";
    private android.widget.TextView vodFsBtn;
    /** 桌面图标冷启动：进视频房就直接起播刷剧，不停在「放映室」列表上 */
    private boolean autoFeedStart = false;
    private boolean autoFeedFired = false;

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override
    protected void onCreate(Bundle b) {
        // 冷启动计时：开屏这一小段只允许一条下载独占带宽（见 HgApi.BOOT_GATE）
        try { HgApi.markBoot(); } catch (Throwable ignored) { }
        super.onCreate(b);
        System.setProperty("java.net.preferIPv4Stack", "true");
        // 屏幕方向：默认跟手机系统「自动旋转」走；也能在客厅设置里锁竖/锁横
        try {
            orientMode = getSharedPreferences("dfz", 0).getString("orient_mode", "auto");
        } catch (Throwable ignored) { }
        applyOrientMode();
        if (getIntent() != null && ACTION_ROOM_DSH.equals(getIntent().getAction())) {
            room = "dsh";
            DshNotify.cancel(this);
        } else if (getIntent() != null && getIntent().getStringExtra("room") != null) {
            room = getIntent().getStringExtra("room");
        } else if (getIntent() != null && getIntent().getStringExtra("dfzRoom") != null) {
            room = getIntent().getStringExtra("dfzRoom");
        } else {
            // 桌面图标冷启动：直接进「看视频」刷剧流起播，不再先摆一层客厅首页。
            // 客厅仍可达：vod 顶栏「客厅」入口 / 返回键退到底。
            room = "vod";
        }
        // 带 qkw 进来 = 直接用播放器的「搜红果」搜这个词（深链/Agent 用得上）
        roomNow = room;
        // 从桌面/系统启动器点图标进来（不是深链、不带 room/qkw）：
        // 视频房一加载完就自动起播，不停在「放映室」列表上等用户再点一次
        try {
            android.content.Intent la = getIntent();
            autoFeedStart = "vod".equals(room) && la != null
                    && android.content.Intent.ACTION_MAIN.equals(la.getAction())
                    && la.hasCategory(android.content.Intent.CATEGORY_LAUNCHER)
                    && la.getStringExtra("qkw") == null
                    && la.getStringExtra("dfzRoom") == null;
        } catch (Throwable ignored) { }
        final String qkw = getIntent() == null ? null : getIntent().getStringExtra("qkw");
        if (qkw != null && !qkw.trim().isEmpty()) {
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(new Runnable() {
                public void run() {
                    try {
                        android.content.Intent it = new android.content.Intent(RoomWebActivity.this, VideoActivity.class);
                        it.putExtra("qkw", qkw);
                        it.putExtra("portrait", true);
                        it.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
                        startActivity(it);
                    } catch (Throwable e) {
                        android.util.Log.e("dafeizhu", "qkw start fail " + e.getMessage(), e);
                    }
                }
            }, 400);
        }
        int bg = barColor();
        FrameLayout root = new FrameLayout(this);
        shell = root;
        root.setBackgroundColor(bg);
        // 发布包默认关掉 WebView 调试口：开启时任何本机 App 都能通过 CDP 驱动这个页面
        WebView.setWebContentsDebuggingEnabled(webviewDebugAllowed());
        web = new WebView(this);
        WEB = new java.lang.ref.WeakReference<WebView>(web);
        web.setBackgroundColor(bg);
        topInset = sysRes("status_bar_height");
        navInset = sysRes("navigation_bar_height");
        applyBarTheme();
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        // 不再无条件放行混合内容；本机 127.0.0.1 明文服务由导航白名单单独放行
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setSupportZoom(false);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setTextZoom(100);
        s.setLoadWithOverviewMode(false);
        s.setUseWideViewPort(true);
        // assets 页面经 shouldInterceptRequest 直接读 APK，启用缓存能省掉冷启动的重复解码；
        // 但换版本后必须清一次，否则升级完界面还是旧的。调试包始终不吃缓存，改完即生效。
        boolean dbgCache = webviewDebugAllowed();
        int vc = 0;
        try { vc = getPackageManager().getPackageInfo(getPackageName(), 0).versionCode; } catch (Throwable ignored) { }
        android.content.SharedPreferences spCache = getSharedPreferences("dfz", 0);
        boolean vcChanged = spCache.getInt("last_version_code", 0) != vc;
        s.setCacheMode(dbgCache ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        if (dbgCache || vcChanged) {
            web.clearCache(true);
            spCache.edit().putInt("last_version_code", vc).apply();
        }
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
        // 红果播放：下载 + 解密 + 本机供给都走原生（网页做不了随机写文件与 AES 批量解密）
        web.addJavascriptInterface(new HgApi(web), "HG");
        // 上次开着桌宠就接着开
        try {
            android.content.SharedPreferences sp = getSharedPreferences("dfz", 0);
            if (sp.getBoolean("pet_on", false)
                    && (android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this))
                    && !PetService.running()) {
                Intent pet = new Intent(this, PetService.class);
                if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(pet);
                else startService(pet);
            }
        } catch (Exception ignored) { }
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
                android.util.Log.i("dafeizhu", "finished " + safeUrl(url));
                // 房间以实际 URL 为准：首页卡片走 location.href 跳转，room 字段不会跟着变，
                // 不校正的话从客厅进音乐房拿不到 LEGACY_CSS、进视频房拿不到 VOD_FS。
                if (url != null && url.startsWith("https://app.local")) {
                    String p = Uri.parse(url).getPath();
                    if (p == null || p.isEmpty() || p.equals("/") || p.equals("/index.html")) room = "home";
                    else if (p.startsWith("/vod/")) room = "vod";
                    else if (p.startsWith("/music/")) room = "music";
                    else if (p.startsWith("/magnet/")) room = "magnet";
                    else if (p.startsWith("/book/")) room = "book";
                    roomNow = room;
                    // 只有 DSH 房间需要这枚「回客厅」胶囊，回到别的房间就收起
                    showDshHome("dsh".equals(room));
                }
                // TAPFIX 已停用：div 点击本身正常，转发会造成双触发
                v.evaluateJavascript(SWIPE, null);
                v.evaluateJavascript(KBFIX, null);
                // 视频房倍速/全屏改由原生悬浮控件处理
                if ("vod".equals(room)) {
                    v.evaluateJavascript(VOD_FS, null);
                    // 图标冷启动：照「开屏片单」直接进原生播放器（第 1 集文件还在
                    // 磁盘上就是秒开）；片单没有/失效时 JS 自己落回取榜单那条路。
                    // 只自动来一次，用户从播放器退回来就停在网页那页，不再反复弹播放器。
                    if (autoFeedStart && !autoFeedFired) {
                        autoFeedFired = true;
                        v.evaluateJavascript("setTimeout(function(){try{var f=window.__dfzFeedFast;if(!f||!f()){window.__dfzFeedStart&&window.__dfzFeedStart();}}catch(e){}},280)", null);
                    }
                }
                if ("music".equals(room)) {
                    v.evaluateJavascript(LEGACY_CSS, null);
                    v.evaluateJavascript("(function(){if(window.__openFix)return;window.__openFix=1;document.addEventListener('click',function(e){var el=e.target&&e.target.closest?e.target.closest('[data-act=\"play-row\"],[data-act=\"play-list-all\"],[data-act=\"hero-play\"]'):null;if(!el)return;setTimeout(function(){try{var p=document.getElementById('player');if(p&&!p.classList.contains('open')&&typeof openPlayer==='function')openPlayer();}catch(x){}},900);},true);})()", null);
                }
                // DSH 落地页自己那枚「‹ 客厅」和原生胶囊重叠，藏掉网页里那枚
                if ("dsh".equals(room)) {
                    v.evaluateJavascript("(function(){var b=document.querySelector('.back');if(b)b.style.display='none';})()", null);
                }
                v.evaluateJavascript("(function(){return typeof window.__musicApi + '|' + typeof window.__vodApi + '|' + typeof window.__magnetApi + '|' + typeof window.DFZ + '|http:' + (window.DFZ && typeof window.DFZ.http) + '|hgApp:' + typeof window.HongguoApp + '|hgSrc:' + typeof window.__hgSource + '|HG:' + typeof window.HG})()", value -> android.util.Log.i("dafeizhu", "probe " + value));

                // 调试配置注入：只接受「能解析成 JSON 的纯数据」，且整个 Activity 只注入一次。
                // 旧实现把 Intent 字符串原样拼进 evaluateJavascript，实测任意本机 App
                // 都能借 exported Activity 执行脚本（logcat 出现 console CFG_PROBE_HIT）。
                String cfg = takeIntentCfg();
                if (cfg != null) {
                    v.evaluateJavascript("(function(){try{window.__dfzCfg=" + cfg + ";}catch(e){}})()", null);
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return navAway(req == null || req.getUrl() == null ? null : req.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return navAway(url);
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
        try {
            homeVideo = new TextureView(this);
            homeVideo.setOpaque(false);
            homeVideo.setAlpha(0f);
            homeVideo.setVisibility(View.VISIBLE);
            homeVideo.setFocusable(false);
            homeVideo.setClickable(false);
            homeVideo.setOnTouchListener((v, e) -> false);
            homeVideo.setSurfaceTextureListener(new TextureView.SurfaceTextureListener() {
                public void onSurfaceTextureAvailable(SurfaceTexture st, int w, int h) {
                    try {
                        if (homeVideoSurface != null) homeVideoSurface.release();
                        homeVideoSurface = new Surface(st);
                        android.util.Log.i("dafeizhu", "homeVideo surface " + w + "x" + h);
                        if (homeVideoMp != null) {
                            try { homeVideoMp.setSurface(homeVideoSurface); } catch (Throwable ignored) { }
                        }
                    } catch (Throwable ignored) { }
                }
                public void onSurfaceTextureSizeChanged(SurfaceTexture st, int w, int h) {
                    applyHomeVideoMatrix();
                }
                public boolean onSurfaceTextureDestroyed(SurfaceTexture st) {
                    try {
                        if (homeVideoSurface != null) { homeVideoSurface.release(); homeVideoSurface = null; }
                    } catch (Throwable ignored) { }
                    return true;
                }
                public void onSurfaceTextureUpdated(SurfaceTexture st) { }
            });
            FrameLayout.LayoutParams vlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
            vlp.gravity = Gravity.TOP;
            root.addView(homeVideo, vlp);
            android.util.Log.i("dafeizhu", "homeVideo texture created");
        } catch (Throwable ignored) { }
        setContentView(root);
        IslandService.ensure(this);
        askOverlayOnce();
        Ui.fitSystemBars(root, 0, 0, 0, 0, false);
        Ui.lightBars(this);
        if ("dsh".equals(room)) showDshHome(true);
        String extraQ = getIntent() != null ? getIntent().getStringExtra("q") : null;
        String startUrl = "home".equals(room) ? "https://app.local/" : "https://app.local/" + room + "/index.html";
        if (extraQ != null) startUrl += "?q=" + Uri.encode(extraQ);
        web.loadUrl(startUrl);
    }

    /** singleTask：App 已开着时再被拉起（桌宠双击回客厅 / 通知点进来），
     *  必须按新意图切房间，否则只是把旧页面顶到前台，点了像没点。 */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String r = intent == null ? null : intent.getStringExtra("room");
        if (r == null && intent != null && ACTION_ROOM_DSH.equals(intent.getAction())) {
            r = "dsh";
            DshNotify.cancel(this);
        }
        if (r == null || r.isEmpty()) {
            // 从桌面图标又点进来：播放器已经关了（人停在网页列表）就重新起播，
            // 保持「点开就是正在放的那一屏」，不用再自己去点一部
            try {
                boolean launcher = intent != null
                        && android.content.Intent.ACTION_MAIN.equals(intent.getAction())
                        && intent.hasCategory(android.content.Intent.CATEGORY_LAUNCHER);
                if (launcher && "vod".equals(room) && web != null && !VideoActivity.alive()) {
                    web.evaluateJavascript("setTimeout(function(){try{var f=window.__dfzFeedFast;if(!f||!f()){window.__dfzFeedStart&&window.__dfzFeedStart();}}catch(e){}},200)", null);
                }
            } catch (Throwable ignored) { }
            return;
        }
        room = r;
        roomNow = r;
        showDshHome("dsh".equals(r));
        String url = "home".equals(r) ? "https://app.local/" : "https://app.local/" + r + "/index.html";
        String q = intent == null ? null : intent.getStringExtra("q");
        if (q == null || q.isEmpty()) q = intent == null ? null : intent.getStringExtra("qkw");
        if (q != null && !q.isEmpty()) url += "?q=" + Uri.encode(q);
        boolean hasQ = q != null && !q.isEmpty();
        if (web != null && (!url.equals(web.getUrl()) || hasQ)) web.loadUrl(url);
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
            // 页面每次都要拿最新的（换版本后立刻生效）；CSS/JS/图标在同一个版本里不会变，让 WebView 直接吃缓存，
            // 不再每次打开房间都从 APK 里重新读一遍、重新解析一遍。
            boolean page = assetPath.endsWith(".html") || assetPath.endsWith(".htm");
            hd.put("Cache-Control", page ? "no-store, must-revalidate" : "public, max-age=86400");
            if (!page) hd.put("Pragma", "cache");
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
                // 番茄小说官网对移动 UA 直接回 404（内容还在，但只给桌面版全量数据），
                // 所以这里按站点切 UA，别一个 UA 打天下。
                String ua = "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36";
                if (target.contains("fanqienovel.com")) {
                    ua = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";
                }
                c.setRequestProperty("User-Agent", ua);
                c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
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
            android.util.Log.i("dafeizhu", "imgerr " + e);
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
            c.setRequestProperty("Accept-Encoding", "identity");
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
                    if (t.length() == 0) { sb.append(line).append("\n"); continue; }
                    String dir1 = target.substring(0, target.lastIndexOf('/') + 1);
                    if (t.startsWith("#")) {
                        // ★ 加密流的密钥地址藏在标签里：#EXT-X-KEY:METHOD=AES-128,URI="enc.key"
                        //   以前只改行首地址、跳过 # 开头的行，密钥就会按 /proxy?u=... 的
                        //   相对路径解析成 /enc.key（404），AES 解密失败 → 播放器一直转圈。
                        //   EXT-X-MAP / EXT-X-MEDIA 的 URI 同理。
                        if (t.indexOf("URI=\"") >= 0) {
                            StringBuilder out = new StringBuilder();
                            int p = 0;
                            while (true) {
                                int k = t.indexOf("URI=\"", p);
                                if (k < 0) { out.append(t.substring(p)); break; }
                                int e = t.indexOf('"', k + 5);
                                if (e < 0) { out.append(t.substring(p)); break; }
                                String uri = t.substring(k + 5, e);
                                out.append(t, p, k + 5);
                                if (uri.startsWith("http")) {
                                    out.append(uri);
                                } else {
                                    String abs2 = uri.startsWith("/") ? origin + uri : dir1 + uri;
                                    out.append("/proxy?u=").append(b64uEncode(abs2));
                                }
                                out.append('"');
                                p = e + 1;
                            }
                            sb.append(out.toString()).append("\n");
                        } else {
                            sb.append(line).append("\n");
                        }
                        continue;
                    }
                    String abs = t.startsWith("http") ? t : (t.startsWith("/") ? origin + t : dir + t);
                    sb.append("/proxy?u=").append(b64uEncode(abs)).append("\n");
                }
                return new WebResourceResponse("application/vnd.apple.mpegurl", "utf-8",
                        new ByteArrayInputStream(sb.toString().getBytes("UTF-8")));
            }
            // 分片/媒体：边下边喂播放器，不再整段缓冲进内存才回第一字节。
            // 旧做法一个 2MB 分片要等全部下完才出数据，起播和seek都慢一截；
            // 流式转发后首字节延迟≈上游首字节延迟。注意不能 disconnect，
            // WebView 会在自己的线程上继续读这个流。
            long clen = c.getContentLengthLong();
            WebResourceResponse r = new WebResourceResponse(ct, null, in);
            java.util.HashMap<String, String> hd = new java.util.HashMap<>();
            hd.put("Access-Control-Allow-Origin", "*");
            hd.put("Cache-Control", "no-store");
            if (clen > 0) hd.put("Content-Length", String.valueOf(clen));
            r.setResponseHeaders(hd);
            if (code >= 400) r.setStatusCodeAndReasonPhrase(code, "Error");
            return r;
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


    private static boolean isHeif(byte[] b) {
        if (b == null || b.length < 12) return false;
        return b[4] == 'f' && b[5] == 't' && b[6] == 'y' && b[7] == 'p';
    }

    /** HEIC → JPEG。失败返回 null，调用方原样返回。 */
    private static byte[] heifToJpeg(byte[] raw) {
        try {
            if (android.os.Build.VERSION.SDK_INT < 28) return null;
            android.graphics.BitmapFactory.Options o = new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            o.inSampleSize = 1;
            int max = Math.max(o.outWidth, o.outHeight);
            while (max / o.inSampleSize > 900) o.inSampleSize *= 2;
            o.inJustDecodeBounds = false;
            android.graphics.Bitmap bmp = android.graphics.BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            if (bmp == null) return null;
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, bo);
            bmp.recycle();
            return bo.toByteArray();
        } catch (Throwable e) {
            return null;
        }
    }

private byte[][] fetchImage(String full, String h) {
        String[] tries = new String[]{full, full.replace("+", "%2B")};
        for (int i = 0; i < tries.length; i++) {
            if (i == 1 && tries[1].equals(full)) break;
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(tries[i]).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(12000);
                c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; MIX 2S) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/83.0.4103.101 Mobile Safari/537.36");
                c.setRequestProperty("Referer", "https://" + h + "/");
                c.setInstanceFollowRedirects(true);
                int code = c.getResponseCode();
                if (code >= 400) continue;
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                InputStream in = c.getInputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
                in.close();
                String type = c.getContentType();
                if (type == null || !type.startsWith("image/")) type = "image/jpeg";
                return new byte[][]{bo.toByteArray(), type.getBytes("UTF-8")};
            } catch (Exception e) { }
        }
        return null;
    }

    private WebResourceResponse proxyImage(String src) {
        try {
            if (src == null) return null;
            String full = URLDecoder.decode(src, "UTF-8");
            Uri u = Uri.parse(full);
            String h = u.getHost() == null ? "" : u.getHost();
            if (h.isEmpty()) return null;
            // 番茄/红果图床的签名是裸 base64，+/= 不转义会被 CDN 按空格解码 → 403。
            int si = full.indexOf("x-signature=");
            if (si > 0) {
                String head = full.substring(0, si + 12);
                String sig = full.substring(si + 12);
                if (sig.indexOf('%') < 0) {
                    sig = sig.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D");
                    full = head + sig;
                }
            }
            byte[][] got = IMG_CACHE.get(full);
            if (got == null) {
                got = fetchImage(full, h);
                if (got != null) IMG_CACHE.put(full, got);
            }
            if (got == null) {
                android.util.Log.i("dafeizhu", "imgerr " + full);
                return null;
            }
            byte[] data = got[0];
            String type = new String(got[1], "UTF-8");
            java.util.HashMap<String, String> hd2 = new java.util.HashMap<>();
            hd2.put("Cache-Control", "public, max-age=86400");
            if (type.contains("heic") || type.contains("heif") || isHeif(data)) {
                byte[] jpg = heifToJpeg(data);
                if (jpg != null) {
                    WebResourceResponse rr2 = new WebResourceResponse("image/jpeg", null, new ByteArrayInputStream(jpg));
                    rr2.setResponseHeaders(hd2);
                    return rr2;
                }
            }
            WebResourceResponse rr3 = new WebResourceResponse(type, null, new ByteArrayInputStream(data));
            rr3.setResponseHeaders(hd2);
            return rr3;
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

        final android.widget.TextView fsBtn = new android.widget.TextView(this);
        vodFsBtn = fsBtn;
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
            if (vodFs) { vodExitFs(); return; }
            web.evaluateJavascript("(function(){try{return String(window.__dfzOrient||'');}catch(e){return '';}})()",
                    val -> {
                        String o = val == null ? "" : val.replace("\"", "").replace("'", "").trim();
                        vodEnterFs("v".equals(o));
                    });
        });
    }

    /** 网页识别到画面是竖的/横的，把全屏按钮文案换掉。 */
    public void onVodOrient(String o) {
        vodOrient = o == null ? "" : o;
        if (vodFsBtn != null && !vodFs) vodFsBtn.setText("v".equals(vodOrient) ? "竖屏全屏" : "全屏");
    }

    /** 网页里那个全屏键也走同一条路。 */
    public void onVodFull(boolean on) {
        if (web == null) return;
        if (!on) { vodExitFs(); return; }
        if (vodFs) return;
        web.evaluateJavascript("(function(){try{return String(window.__dfzOrient||'');}catch(e){return '';}})()",
                val -> {
                    String o = val == null ? "" : val.replace("\"", "").replace("'", "").trim();
                    vodEnterFs("v".equals(o));
                });
    }

    /**
     * 进全屏。竖屏短剧不转屏（转过去反而成两条黑边），保持竖屏 + 沉浸式，
     * 画面 contain 留边，烧在片子里的字幕不会被裁。横屏剧照旧转横屏。
     */
    private void vodEnterFs(boolean vertical) {
        vodFs = true;
        fsForcedOrient = true;
        if (!vertical) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        } else {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        }
        web.evaluateJavascript("(function(){var b=document.body;"
                + "b.classList.add('dfz-fs');b.classList.add('is-fullscreen');"
                + "b.classList.toggle('is-video-vertical'," + vertical + ");"
                + "if(window.__dfzSyncFs)window.__dfzSyncFs(true);"
                + "if(window.__dfzApplyOrient)window.__dfzApplyOrient();})()", null);
        getWindow().getDecorView().setSystemUiVisibility(
                android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                        | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
        if (vodFsBtn != null) vodFsBtn.setText(vertical ? "退出竖屏" : "退出全屏");
        PetService.setHidden(true);
    }

    private void vodExitFs() {
        vodFs = false;
        fsForcedOrient = false;
        // 退出全屏后回到用户选的方向（默认跟随系统），不再死锁竖屏
        applyOrientMode();
        if (web != null) {
            web.evaluateJavascript("(function(){var b=document.body;b.classList.remove('dfz-fs');b.classList.remove('is-fullscreen');"
                    + "if(window.__dfzSyncFs)window.__dfzSyncFs(false);"
                    + "if(window.__dfzApplyOrient)window.__dfzApplyOrient();})()", null);
        }
        getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_VISIBLE);
        if (vodFsBtn != null) vodFsBtn.setText("v".equals(vodOrient) ? "竖屏全屏" : "全屏");
        PetService.setHidden(false);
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

    // ===== 首页内嵌原生预览 =====
    public void homeVideoShow(final String url, final float topCss, final float heightCss, final boolean muted) {
        if (url == null || url.length() == 0) return;
        homeVideoVisible = true;
        homeVideoMuted = muted;
        android.util.Log.i("dafeizhu", "homeVideoShow " + safeUrl(url) + " top=" + topCss + " h=" + heightCss + " muted=" + muted);
        final float d = getResources().getDisplayMetrics().density;
        final int top = Math.max(0, Math.round(topCss * d));
        final int h = Math.max(1, Math.round(heightCss * d));
        runOnUiThread(() -> {
            try {
                if (homeVideo == null) { android.util.Log.e("dafeizhu", "homeVideoShow ui null"); return; }
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h);
                lp.gravity = Gravity.TOP;
                lp.topMargin = top;
                homeVideo.setLayoutParams(lp);
                if (!url.equals(homeVideoUrl)) {
                    homeVideoUrl = url;
                    homeVideo.setAlpha(0f);
                    final String u = url;
                    homeVideo.post(() -> startHomeVideo(u));
                } else if (homeVideoMp != null) {
                    homeVideo.setAlpha(1f);
                    try { homeVideoMp.start(); } catch (Throwable ignored) { }
                }
                applyHomeVideoMute();
            } catch (Throwable ignored) { }
        });
    }

    private void startHomeVideo(final String url) {
        runOnUiThread(() -> {
            try {
                releaseHomeVideoMp();
                MediaPlayer mp = new MediaPlayer();
                homeVideoMp = mp;
                mp.setLooping(true);
                applyHomeVideoMute();
                mp.setOnPreparedListener(m -> {
                    homeVideoW = m.getVideoWidth();
                    homeVideoH = m.getVideoHeight();
                    android.util.Log.i("dafeizhu", "homeVideo prepared " + homeVideoW + "x" + homeVideoH + " dur=" + m.getDuration());
                    applyHomeVideoMatrix();
                    try { if (homeVideoSurface != null) m.setSurface(homeVideoSurface); } catch (Throwable ignored) { }
                    if (homeVideo != null) homeVideo.setAlpha(1f);
                    if (homeVideoVisible) {
                        try { m.start(); } catch (Throwable ignored) { }
                    }
                });
                mp.setOnVideoSizeChangedListener((m, w, h) -> {
                    homeVideoW = w; homeVideoH = h;
                    applyHomeVideoMatrix();
                });
                mp.setOnErrorListener((m, what, extra) -> {
                    android.util.Log.e("dafeizhu", "homeVideo error " + what + "/" + extra);
                    if (homeVideo != null) homeVideo.setAlpha(0f);
                    return true;
                });
                try { if (homeVideoSurface != null) mp.setSurface(homeVideoSurface); } catch (Throwable ignored) { }
                mp.setDataSource(getApplicationContext(), Uri.parse(url));
                mp.prepareAsync();
            } catch (Throwable e) {
                android.util.Log.e("dafeizhu", "homeVideo start fail " + e);
            }
        });
    }

    private void releaseHomeVideoMp() {
        try {
            if (homeVideoMp != null) {
                try { homeVideoMp.stop(); } catch (Throwable ignored) { }
                homeVideoMp.reset();
                homeVideoMp.release();
            }
        } catch (Throwable ignored) { }
        homeVideoMp = null;
    }

    private void setHomeVideoVolume() {
        try {
            if (homeVideoMp != null) {
                float v = homeVideoMuted ? 0f : 1f;
                homeVideoMp.setVolume(v, v);
            }
        } catch (Throwable ignored) { }
    }

    private void applyHomeVideoMatrix() {
        try {
            if (homeVideo == null || homeVideoW <= 0 || homeVideoH <= 0) return;
            int vw = homeVideo.getWidth();
            int vh = homeVideo.getHeight();
            if (vw <= 0 || vh <= 0) return;
            float va = vw / (float) vh;
            float ma = homeVideoW / (float) homeVideoH;
            float sx = 1f, sy = 1f;
            if (ma > va) sx = ma / va;
            else sy = va / ma;
            Matrix m = new Matrix();
            m.setScale(sx, sy, vw / 2f, vh / 2f);
            homeVideo.setTransform(m);
        } catch (Throwable ignored) { }
    }

    public void homeVideoHide() {
        homeVideoVisible = false;
        runOnUiThread(() -> {
            try {
                if (homeVideoMp != null && homeVideoMp.isPlaying()) homeVideoMp.pause();
                if (homeVideo != null) homeVideo.setAlpha(0f);
            } catch (Throwable ignored) { }
        });
    }

    /** 网页弹层要压在原生预览上：把 TextureView 临时调淡，关掉弹层再恢复。 */
    public void homeVideoDim(final float alpha) {
        runOnUiThread(() -> {
            try {
                if (homeVideo != null && homeVideoVisible) {
                    homeVideo.setAlpha(Math.max(0f, Math.min(1f, alpha)));
                }
            } catch (Throwable ignored) { }
        });
    }

    public void homeVideoPause() {
        homeVideoVisible = true;
        runOnUiThread(() -> {
            try {
                if (homeVideoMp != null && homeVideoMp.isPlaying()) homeVideoMp.pause();
            } catch (Throwable ignored) { }
        });
    }

    public void homeVideoResume() {
        homeVideoVisible = true;
        runOnUiThread(() -> {
            try {
                if (homeVideoMp != null) {
                    if (homeVideo != null) homeVideo.setAlpha(1f);
                    homeVideoMp.start();
                } else if (homeVideoUrl.length() > 0) {
                    if (homeVideo != null) homeVideo.setAlpha(0f);
                    startHomeVideo(homeVideoUrl);
                }
            } catch (Throwable ignored) { }
        });
    }

    public void homeVideoToggle() {
        homeVideoVisible = true;
        runOnUiThread(() -> {
            try {
                if (homeVideoMp == null) return;
                if (homeVideoMp.isPlaying()) homeVideoMp.pause();
                else {
                    if (homeVideo != null) homeVideo.setAlpha(1f);
                    homeVideoMp.start();
                }
            } catch (Throwable ignored) { }
        });
    }

    public void homeVideoMute(final boolean muted) {
        homeVideoMuted = muted;
        runOnUiThread(this::setHomeVideoVolume);
    }

    private void applyHomeVideoMute() {
        setHomeVideoVolume();
    }

    /** DSH 里没有「回客厅」的入口：原生挂一枚小胶囊，DSH 自己的页面怎么跳都在。 */
    private void showDshHome(boolean on) {
        try {
            if (!on) {
                if (dshHome != null) dshHome.setVisibility(View.GONE);
                return;
            }
            if (dshHome == null) {
                final android.widget.TextView t = new android.widget.TextView(this);
                t.setText("‹ 客厅");
                t.setTextSize(12.5f);
                t.setTextColor(0xFFF3EDE3);
                t.setGravity(Gravity.CENTER);
                t.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 13), Ui.dp(this, 7));
                android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
                g.setColor(0xD9161719);
                g.setCornerRadius(Ui.dp(this, 99));
                g.setStroke(Ui.dp(this, 1), 0x40C9A26B);
                t.setBackground(g);
                t.setElevation(Ui.dp(this, 24));
                t.setClickable(true);
                t.setOnClickListener(v -> goLivingRoom());
                dshHome = t;
            }
            if (dshHome.getParent() == null && shell != null) {
                FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.rightMargin = Ui.dp(this, 10);
                lp.topMargin = topInset + Ui.dp(this, 8);
                shell.addView(dshHome, lp);
            }
            dshHome.setVisibility(View.VISIBLE);
            dshHome.bringToFront();
        } catch (Throwable ignored) { }
    }

    /** 按当前设置请求方向：auto 交给系统（跟随手机「自动旋转」开关）。 */
    private void applyOrientMode() {
        try {
            int o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_USER;
            if ("portrait".equals(orientMode)) {
                o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT;
            } else if ("landscape".equals(orientMode)) {
                o = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE;
            }
            setRequestedOrientation(o);
        } catch (Throwable ignored) { }
    }

    public String getOrientMode() { return orientMode; }

    /** 客厅设置抽屉改方向：立刻生效并记住。 */
    public void setOrientMode(String m) {
        if (!"portrait".equals(m) && !"landscape".equals(m)) m = "auto";
        orientMode = m;
        try {
            getSharedPreferences("dfz", 0).edit().putString("orient_mode", m).apply();
        } catch (Throwable ignored) { }
        if (!vodFs) applyOrientMode();
        notifyOrientMode();
    }

    private void notifyOrientMode() {
        if (web == null) return;
        web.evaluateJavascript("(function(){try{window.__dfzOrientMode&&window.__dfzOrientMode('"
                + orientMode + "');}catch(e){}})()", null);
    }

    private void goLivingRoom() {
        room = "home";
        roomNow = "home";
        showDshHome(false);
        applyBarTheme();
        if (web != null) web.loadUrl("https://app.local/");
    }

    /* ───────── 调试开关 / Intent 配置 / 导航白名单 ───────── */

    /** Intent 配置只消费一次，防止 onPageFinished 反复注入。 */
    private boolean cfgConsumed = false;

    /** 清单 meta-data dfz.webviewDebug=true 或 debuggable 包才开 WebView 调试。 */
    private boolean webviewDebugAllowed() {
        try {
            android.content.pm.ApplicationInfo ai = getApplicationInfo();
            if (ai != null && (ai.flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) return true;
            android.content.pm.ApplicationInfo app = getPackageManager().getApplicationInfo(
                    getPackageName(), android.content.pm.PackageManager.GET_META_DATA);
            if (app != null && app.metaData != null && app.metaData.getBoolean("dfz.webviewDebug", false)) return true;
        } catch (Throwable ignored) { }
        return false;
    }

    /** 取 Intent 调试配置：必须能解析成 JSON，长度受限，取完清 extra。 */
    private String takeIntentCfg() {
        if (cfgConsumed) return null;
        cfgConsumed = true;
        Intent it = getIntent();
        if (it == null) return null;
        String raw = it.getStringExtra("cfg");
        if (raw == null) {
            String b64 = it.getStringExtra("cfgb64");
            if (b64 != null) {
                try {
                    raw = new String(android.util.Base64.decode(b64, android.util.Base64.DEFAULT), "UTF-8");
                } catch (Throwable ignored) { raw = null; }
            }
        }
        it.removeExtra("cfg");
        it.removeExtra("cfgb64");
        if (raw == null) return null;
        raw = raw.trim();
        if (raw.length() < 2 || raw.length() > 32768) return null;
        try {
            if (raw.charAt(0) == '{') return new org.json.JSONObject(raw).toString();
            if (raw.charAt(0) == '[') return new org.json.JSONArray(raw).toString();
        } catch (Throwable ignored) { }
        return null;
    }

    /** 只让本地页面留在 WebView；外部链接交系统浏览器，原生桥不跟着出去。 */
    private boolean navAway(String u) {
        if (u == null || u.isEmpty()) return false;
        Uri uri = Uri.parse(u);
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase();
        if ("https".equals(scheme) && "app.local".equals(host)) return false;
        if (("http".equals(scheme) || "https".equals(scheme))
                && ("127.0.0.1".equals(host) || "localhost".equals(host))) return false;
        if ("about".equals(scheme) || "blob".equals(scheme) || "data".equals(scheme)) return false;
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, uri);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
        } catch (Throwable ignored) { }
        return true;
    }

    /** 日志脱敏：只保留 scheme+host+path，丢掉 query（常带签名/一次性 token）。 */
    private static String safeUrl(String u) {
        if (u == null) return "-";
        try {
            Uri x = Uri.parse(u);
            String p = x.getPath() == null ? "" : x.getPath();
            if (p.length() > 60) p = p.substring(0, 60) + "…";
            return (x.getScheme() == null ? "?" : x.getScheme()) + "://"
                    + (x.getHost() == null ? "?" : x.getHost()) + p + (x.getQuery() == null ? "" : "?<redacted>");
        } catch (Throwable t) {
            return "<url>";
        }
    }

    @Override
    public void onBackPressed() {
        if (vodFs) {
            vodExitFs();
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

    /** DSH 是纯黑界面，系统栏跟着黑，别留一条刺眼白条。 */
    private int barColor() {
        return Color.parseColor("dsh".equals(room) ? "#151517" : "#F7F3EC");
    }

    private void applyBarTheme() {
        boolean dark = "dsh".equals(room);
        int bg = barColor();
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().setStatusBarColor(bg);
        getWindow().setNavigationBarColor(bg);
        int vis = View.SYSTEM_UI_FLAG_VISIBLE;
        if (!dark) {
            vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            if (android.os.Build.VERSION.SDK_INT >= 26) vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);
    }

    /** 灵动岛是系统悬浮窗，第一次要用户给「显示在其他应用上层」权限。 */
    @Override protected void onResume() {
        super.onResume();
        // 从原生刷剧播放器回来时，它把状态栏染黑了；按当前房间重新贴一次
        if (!vodFs) {
            try { applyBarTheme(); } catch (Throwable ignored) { }
        }
        NowPlaying.fg = true;
        fgNow = true;
        roomNow = room;
        IslandService.ensure(this);
        if (vodFs) PetService.setHidden(true);
    }

    @Override protected void onPause() {
        NowPlaying.fg = false;
        fgNow = false;
        // 全屏/抽屉里切去别的 App（比如进游戏），别让桌宠一直藏着
        PetService.setHidden(false);
        try { if (homeVideoMp != null && homeVideoMp.isPlaying()) homeVideoMp.pause(); } catch (Throwable ignored) { }
        super.onPause();
    }

    private void askOverlayOnce() {
        if (android.os.Build.VERSION.SDK_INT < 23) return;
        try {
            if (android.provider.Settings.canDrawOverlays(this)) return;
            android.content.SharedPreferences sp = getSharedPreferences("dfz", 0);
            if (sp.getBoolean("overlay_asked", false)) return;
            sp.edit().putBoolean("overlay_asked", true).apply();
            android.widget.Toast.makeText(this, "开启「显示在其他应用上层」，灵动岛才能在后台显示", android.widget.Toast.LENGTH_LONG).show();
            startActivity(new android.content.Intent(
                    android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable ignored) {}
    }

    private void closeRoom() {
        // 房间页边缘返回：先回客厅，客厅里再返回才真的退出 App
        if (web != null) {
            String u = web.getUrl();
            // DSH 工作台跑在本地代理（http://127.0.0.1:port），返回键不该把 App 整个退掉
            if (u != null && u.startsWith("http://127.0.0.1:")) {
                roomNow = "home";
                web.loadUrl("https://app.local/");
                return;
            }
            if (u != null && u.startsWith("https://app.local") && !u.equals("https://app.local/")) {
                roomNow = "home";
                web.loadUrl("https://app.local/");
                return;
            }
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        // 真正按配置判断横竖：平时是「跟随系统」，requestedOrientation 一直是 USER，
        // 以前拿 requestedOrientation 判断会把普通横屏当成没转，系统栏/内边距都不更新。
        boolean land = c.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
        boolean immersive = vodFs && land;
        final int[] flags = immersive
                ? new int[]{android.view.View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                    | android.view.View.SYSTEM_UI_FLAG_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | android.view.View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION}
                : new int[]{android.view.View.SYSTEM_UI_FLAG_VISIBLE
                    | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
                    | (android.os.Build.VERSION.SDK_INT >= 26 ? android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR : 0)};
        if (immersive) {
            getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                getWindow().getAttributes().layoutInDisplayCutoutMode =
                        android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                getWindow().setAttributes(getWindow().getAttributes());
            }
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if (!"dsh".equals(room)) applyBarTheme();
        }
        getWindow().getDecorView().setSystemUiVisibility(flags[0]);
        getWindow().getDecorView().postDelayed(() -> {
            getWindow().getDecorView().setSystemUiVisibility(flags[0]);
            if (web != null) web.evaluateJavascript(
                "(function(){var l=" + (land ? "true" : "false") + ";"
                + "var r=document.documentElement;r.classList.toggle('dfz-land',l);"
                + "r.setAttribute('data-orient',l?'land':'port');"
                + "var h=window.innerHeight;r.style.setProperty('--dfz-vh',h+'px');"
                + "try{window.dispatchEvent(new Event('dfz-orient'));}catch(e){}"
                + "try{window.__dfzOriented&&window.__dfzOriented(l);}catch(e){}})()", null);
        }, 260);
        getWindow().getDecorView().postDelayed(() -> getWindow().getDecorView().setSystemUiVisibility(flags[0]), 700);
    }

    @Override
    protected void onDestroy() {
        PetService.setHidden(false);
        try {
            releaseHomeVideoMp();
            if (homeVideo != null) {
                homeVideo = null;
            }
        } catch (Throwable ignored) { }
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
