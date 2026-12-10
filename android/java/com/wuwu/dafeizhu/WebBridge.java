package com.wuwu.dafeizhu;

import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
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

    /** 单次响应/请求体硬上限：超了立刻报错，不把整包攒进内存。 */
    private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;
    private static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024;

    public WebBridge(WebView web) {
        this.web = web;
        this.ctx = web.getContext();
        NetPolicy.init(this.ctx);
    }

    /** 当前联网方式：wifi / mobile / ethernet / none / other / unknown。 */
    @JavascriptInterface
    public String networkType() {
        return NetPolicy.type(ctx);
    }

    /** 视频房网络策略：auto（Wi‑Fi + 流量）/ wifi（仅 Wi‑Fi）。 */
    @JavascriptInterface
    public String netMode() {
        try {
            return ctx.getSharedPreferences(NetPolicy.PREF, android.content.Context.MODE_PRIVATE)
                    .getString(NetPolicy.KEY, "");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 网页切网络设置时同步写进原生；原生播放器/下载也立刻按同一份设置走。 */
    @JavascriptInterface
    public void setNetMode(String mode) {
        NetPolicy.setMode(ctx, mode);
    }

    /** 当前网络策略是否允许联网（仅 Wi‑Fi 且当前是移动数据时为 false）。 */
    @JavascriptInterface
    public boolean netAllowed() {
        return NetPolicy.allowed(ctx);
    }

    /** DSH 引擎状态：state / message / percent / port / ready。 */
    @JavascriptInterface
    public String dshState() {
        DshRuntime r = DshRuntime.get(ctx.getApplicationContext());
        JSONObject o = new JSONObject();
        try {
            o.put("state", r.state());
            o.put("message", r.message());
            o.put("percent", r.percent());
            String u = r.webUrl();
            o.put("ready", u != null);
            o.put("running", r.isRunning());
            o.put("proxy", r.proxyPort());
            o.put("model", r.defaultModel());
            if (u != null) o.put("url", u);
        } catch (Exception ignored) { }
        return o.toString();
    }

    @JavascriptInterface
    public void dshStart() {
        DshRuntime.get(ctx.getApplicationContext()).start();
    }

    /** 由原生发起导航：WebView 83 里 JS 的 location.replace 跳到 127.0.0.1 时偶发不生效。 */
    @JavascriptInterface
    public void dshGo() {
        final String u = DshRuntime.get(ctx.getApplicationContext()).webUrl();
        if (u == null) return;
        web.post(new Runnable() {
            @Override public void run() { web.loadUrl(u); }
        });
    }

    @JavascriptInterface
    public void dshStop() {
        DshRuntime.get(ctx.getApplicationContext()).stop();
    }

    @JavascriptInterface
    public String dshUrl() {
        String u = DshRuntime.get(ctx.getApplicationContext()).webUrl();
        return u == null ? "" : u;
    }

    @JavascriptInterface
    public String dshLog() {
        return DshRuntime.get(ctx.getApplicationContext()).tailLog(24);
    }

    @JavascriptInterface
    public void dshRestart() {
        DshRuntime.get(ctx.getApplicationContext()).restart();
    }

    /** DSH 干活状态：working / title / elapsed / doneTitle / doneSeconds。 */
    @JavascriptInterface
    public String dshWork() {
        return DshWork.statusJson();
    }

    @JavascriptInterface
    public String pref(final String key) {
        try {
            return ctx.getSharedPreferences("dfz", 0).getString(key, "");
        } catch (Throwable t) {
            return "";
        }
    }

    @JavascriptInterface
    public void setPref(final String key, final String value) {
        try {
            ctx.getSharedPreferences("dfz", 0).edit().putString(key, value == null ? "" : value).apply();
            if (DshWork.PREF_ISLAND.equals(key) || DshWork.PREF_NOTIFY.equals(key)) {
                DshWork.setPrefBool(ctx, key, "1".equals(value));
                IslandService.ensure(ctx);
            }
        } catch (Throwable ignored) {}
    }

    /** 当前屏幕方向设置：auto / portrait / landscape。 */
    @JavascriptInterface
    public String orientMode() {
        try {
            RoomWebActivity a = (RoomWebActivity) ctx;
            return a.getOrientMode();
        } catch (Throwable t) {
            return "auto";
        }
    }

    /** 改屏幕方向：auto 跟随系统「自动旋转」，portrait / landscape 是 App 内锁定。 */
    @JavascriptInterface
    public void setOrientMode(final String mode) {
        web.post(new Runnable() {
            @Override public void run() {
                try { ((RoomWebActivity) ctx).setOrientMode(mode); } catch (Throwable ignored) { }
            }
        });
    }

    /** 手机系统「自动旋转」开关现在是开还是关（只读，开关本身得去系统设置里拨）。 */
    @JavascriptInterface
    public boolean systemAutoRotate() {
        try {
            return android.provider.Settings.System.getInt(ctx.getContentResolver(),
                    android.provider.Settings.System.ACCELEROMETER_ROTATION, 1) == 1;
        } catch (Throwable t) {
            return true;
        }
    }

    /** 跳到系统「显示」设置，用户自己去拨自动旋转。 */
    @JavascriptInterface
    public void openDisplaySettings() {
        web.post(new Runnable() {
            @Override public void run() {
                try {
                    android.content.Intent i = new android.content.Intent(
                            android.provider.Settings.ACTION_DISPLAY_SETTINGS);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable ignored) { }
            }
        });
    }

    @JavascriptInterface
    public void openDsh() {
        web.post(new Runnable() {
            @Override public void run() {
                try {
                    android.content.Intent i = new android.content.Intent(ctx, RoomWebActivity.class);
                    i.putExtra("room", "dsh");
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                            | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                            | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    ctx.startActivity(i);
                } catch (Throwable ignored) {}
            }
        });
    }

    /** 异步列出下载目录里的 TXT：结果通过 window.__dfzTxtList(json) 回传，绝不占用 JS 线程。 */
    @JavascriptInterface
    public void txtListAsync() {
        final WebView w = web;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                String json = "[]";
                // 状态必须区分开：权限拒绝 ≠ 空目录 ≠ 扫描失败。
                // 旧实现把三者都回成 []，页面统一显示「没找到 TXT」，等于把权限问题藏起来。
                String status = "ok";
                try {
                    if (android.os.Build.VERSION.SDK_INT >= 23 && ctx.checkSelfPermission(
                            android.Manifest.permission.READ_EXTERNAL_STORAGE)
                            != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                        status = "permission_denied";
                        json = "[]";
                    } else {
                        org.json.JSONArray arr = new org.json.JSONArray();
                        java.io.File d = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                        java.io.File[] fs = d == null ? null : d.listFiles();
                        if (d == null || fs == null) {
                            status = "scan_error";
                        } else {
                            for (java.io.File f : fs) {
                                if (f == null || !f.isFile()) continue;
                                if (!f.getName().toLowerCase().endsWith(".txt")) continue;
                                org.json.JSONObject o = new org.json.JSONObject();
                                o.put("path", f.getAbsolutePath());
                                o.put("name", f.getName().substring(0, f.getName().length() - 4));
                                o.put("size", f.length());
                                o.put("mtime", f.lastModified());
                                arr.put(o);
                            }
                            status = arr.length() == 0 ? "empty" : "ok";
                        }
                        json = arr.toString();
                    }
                } catch (Throwable e) {
                    status = "scan_error";
                    android.util.Log.e("dafeizhu", "txtListAsync fail", e);
                }
                final String st = status;
                final String out = json;
                w.post(new Runnable() {
                    @Override public void run() {
                        try {
                            w.evaluateJavascript("window.__dfzTxtStatus=" + JSONObject.quote(st) + ";window.__dfzTxtList&&window.__dfzTxtList(" + JSONObject.quote(out) + ")", null);
                        } catch (Throwable ignore) { }
                    }
                });
            }
        });
        t.setDaemon(true);
        t.start();
    }

    /** 离线库根目录：App 私有目录优先（可写），旧的 /sdcard 目录作为兼容读源。 */
    private java.io.File[] fqRoots() {
        java.io.File priv = new java.io.File(ctx.getFilesDir(), "fq-offline");
        java.io.File pub = new java.io.File("/sdcard/Download/fq-offline");
        return new java.io.File[] { priv, pub };
    }

    /** 找一本书的目录（两个根都看）。 */
    private java.io.File fqBookDir(String bookId) {
        for (java.io.File r : fqRoots()) {
            java.io.File d = new java.io.File(r, bookId);
            if (d.isDirectory()) return d;
        }
        return new java.io.File(fqRoots()[0], bookId);
    }

    /** 番茄离线库：列出 /sdcard/Download/fq-offline/<bookId>/ 里的书（下载器下好的整本）。 */
    @JavascriptInterface
    public void fqListAsync() {
        final WebView w = web;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                String json = "[]";
                try {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    java.util.LinkedHashMap<String, java.io.File> seen = new java.util.LinkedHashMap<>();
                    for (java.io.File root : fqRoots()) {
                        java.io.File[] dirs = root.listFiles();
                        if (dirs == null) continue;
                        for (java.io.File d : dirs) {
                            if (d == null || !d.isDirectory()) continue;
                            if (!seen.containsKey(d.getName())) seen.put(d.getName(), d);
                        }
                    }
                    for (java.io.File d : seen.values()) {
                        {
                            java.io.File mf = new java.io.File(d, "manifest.json");
                            java.io.File chDir = new java.io.File(d, "chapters");
                            String[] chFiles = chDir.isDirectory() ? chDir.list() : null;
                            int savedCount = chFiles == null ? 0 : chFiles.length;
                            // 在线读到哪章存哪章：没有 manifest 但有章节，也要列出来
                            if (!mf.isFile() && savedCount == 0) continue;
                            org.json.JSONObject o = new org.json.JSONObject();
                            o.put("bookId", d.getName());
                            String title = d.getName(), author = "", desc = "", cover = "";
                            int chapters = savedCount;
                            if (mf.isFile()) try {
                                String ms = readSmall(mf, 2 << 20);
                                org.json.JSONObject m = new org.json.JSONObject(ms);
                                org.json.JSONObject dir = m.optJSONObject("directory");
                                if (dir != null) {
                                    org.json.JSONObject bk = dir.optJSONObject("book");
                                    if (bk != null) {
                                        title = bk.optString("title", title);
                                        author = bk.optString("author", "");
                                        desc = bk.optString("description", "");
                                        cover = bk.optString("cover_url", "");
                                    }
                                    org.json.JSONArray ch = dir.optJSONArray("chapters");
                                    if (ch != null) chapters = ch.length();
                                }
                            } catch (Throwable ignore) { }
                            o.put("title", title);
                            o.put("author", author);
                            o.put("desc", desc);
                            o.put("cover", cover);
                            o.put("chapters", chapters);
                            arr.put(o);
                        }
                    }
                    json = arr.toString();
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "fqListAsync fail", e);
                }
                final String out = json;
                w.post(new Runnable() { @Override public void run() {
                    try { w.evaluateJavascript("window.__dfzFqList&&window.__dfzFqList(" + JSONObject.quote(out) + ")", null); }
                    catch (Throwable ignore) { }
                }});
            }
        });
        t.setDaemon(true); t.start();
    }

    /** 番茄离线库：取某本书的目录（章节标题 + item_id 顺序）。 */
    @JavascriptInterface
    public void fqCatalogAsync(final String bookId) {
        final WebView w = web;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                String json = "[]";
                try {
                    java.io.File mf = new java.io.File(fqBookDir(bookId), "manifest.json");
                    if (mf.isFile()) {
                        org.json.JSONObject m = new org.json.JSONObject(readSmall(mf, 2 << 20));
                        org.json.JSONObject dir = m.optJSONObject("directory");
                        org.json.JSONArray out = new org.json.JSONArray();
                        if (dir != null) {
                            org.json.JSONArray ch = dir.optJSONArray("chapters");
                            for (int i = 0; ch != null && i < ch.length(); i++) {
                                org.json.JSONObject c = ch.optJSONObject(i);
                                if (c == null) continue;
                                org.json.JSONObject o = new org.json.JSONObject();
                                o.put("itemId", c.optString("item_id", ""));
                                o.put("title", c.optString("title", ""));
                                o.put("index", i);
                                out.put(o);
                            }
                        }
                        json = out.toString();
                    }
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "fqCatalogAsync fail", e);
                }
                final String out = json;
                w.post(new Runnable() { @Override public void run() {
                    try { w.evaluateJavascript("window.__dfzFqCatalog&&window.__dfzFqCatalog(" + JSONObject.quote(out) + ")", null); }
                    catch (Throwable ignore) { }
                }});
            }
        });
        t.setDaemon(true); t.start();
    }

    /** 番茄离线库：取一章正文（去掉 HTML 标签，纯文本）。 */
    @JavascriptInterface
    public void fqChapterAsync(final String bookId, final String itemId) {
        final WebView w = web;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                String json = "{\"error\":\"not found\"}";
                try {
                    java.io.File f = new java.io.File(fqBookDir(bookId), "chapters/" + itemId + ".json");
                    if (f.isFile()) {
                        org.json.JSONObject c = new org.json.JSONObject(readSmall(f, 4 << 20));
                        String html = c.optString("content", "");
                        String text = html.replaceAll("(?s)<[^>]*>", "")
                                          .replace("&nbsp;", " ")
                                          .replace("&lt;", "<").replace("&gt;", ">")
                                          .replace("&amp;", "&").replace("&quot;", "\"");
                        org.json.JSONObject o = new org.json.JSONObject();
                        o.put("itemId", itemId);
                        o.put("title", c.optString("title", ""));
                        o.put("text", text.trim());
                        json = o.toString();
                    }
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "fqChapterAsync fail", e);
                }
                final String out = json;
                w.post(new Runnable() { @Override public void run() {
                    try { w.evaluateJavascript("window.__dfzFqChapter&&window.__dfzFqChapter(" + JSONObject.quote(out) + ")", null); }
                    catch (Throwable ignore) { }
                }});
            }
        });
        t.setDaemon(true); t.start();
    }

    /** 写/更新一本书的 manifest（在线书第一次打开时落盘，离线库才有书名和目录）。 */
    @JavascriptInterface
    public void fqSaveManifest(final String bookId, final String title,
                               final String author, final String cover,
                               final String chaptersJson) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    java.io.File dir = new java.io.File(new java.io.File(ctx.getFilesDir(), "fq-offline"), bookId);
                    if (!dir.exists() && !dir.mkdirs()) return;
                    org.json.JSONObject book = new org.json.JSONObject();
                    book.put("book_id", bookId);
                    book.put("title", title == null ? "" : title);
                    book.put("author", author == null ? "" : author);
                    book.put("cover_url", cover == null ? "" : cover);
                    org.json.JSONArray chs = new org.json.JSONArray(chaptersJson == null ? "[]" : chaptersJson);
                    org.json.JSONObject dirObj = new org.json.JSONObject();
                    dirObj.put("book", book);
                    dirObj.put("chapters", chs);
                    org.json.JSONObject m = new org.json.JSONObject();
                    m.put("version", 1);
                    m.put("catalog_schema", 4);
                    m.put("book_id", bookId);
                    m.put("directory", dirObj);
                    m.put("updated_at", System.currentTimeMillis() / 1000);
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(
                            new java.io.File(dir, "manifest.json"));
                    try { fo.write(m.toString().getBytes("UTF-8")); } finally { fo.close(); }
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "fqSaveManifest fail " + e.getMessage(), e);
                }
            }
        });
        t.setDaemon(true); t.start();
    }

    /** 把一章正文落到离线库目录，格式与下载器一致（chapters/<itemId>.json 的 content 字段）。 */
    @JavascriptInterface
    public void fqSaveChapter(final String bookId, final String itemId,
                              final String title, final String text) {
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // ★ 写到 App 私有目录：Android 10+ 分区存储下 /sdcard 写入受权限限制，
                    //   只声明读权限时 save 会静默失败（实测 chapters 一直是 0 个）。
                    java.io.File root = new java.io.File(ctx.getFilesDir(), "fq-offline");
                    java.io.File dir = new java.io.File(root, bookId + "/chapters");
                    if (!dir.exists() && !dir.mkdirs()) {
                        android.util.Log.e("dafeizhu", "fqSaveChapter mkdir fail " + dir);
                        return;
                    }
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("item_id", itemId);
                    o.put("book_id", bookId);
                    o.put("title", title == null ? "" : title);
                    // 存成 <p> 包裹，和下载器落盘的 XHTML 结构对齐，读取侧同一条解析路径
                    StringBuilder html = new StringBuilder("<article>");
                    if (text != null) {
                        String[] lines = text.split("\n+");
                        for (String ln : lines) {
                            String v = ln.trim();
                            if (v.isEmpty()) continue;
                            html.append("<p>").append(v.replace("&", "&amp;").replace("<", "&lt;"))
                                .append("</p>");
                        }
                    }
                    html.append("</article>");
                    o.put("content", html.toString());
                    java.io.FileOutputStream fo = new java.io.FileOutputStream(
                            new java.io.File(dir, itemId + ".json"));
                    try { fo.write(o.toString().getBytes("UTF-8")); } finally { fo.close(); }
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "fqSaveChapter fail " + e.getMessage(), e);
                }
            }
        });
        t.setDaemon(true); t.start();
    }

    private static String readSmall(java.io.File f, int cap) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length(), 1 << 20));
            byte[] buf = new byte[16384];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                if (total + n > cap) n = cap - total;
                if (n <= 0) break;
                bo.write(buf, 0, n); total += n;
                if (total >= cap) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } finally { try { in.close(); } catch (Throwable ignore) { } }
    }

    /** 读一个本地 TXT（上限 8MB；UTF-8 优先，乱码则退 GBK）。 */
    @JavascriptInterface
    public String txtRead(String path) {
        java.io.FileInputStream in = null;
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile() || f.length() > 8L * 1024 * 1024) return "";
            in = new java.io.FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream((int) Math.min(f.length(), 1 << 20));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            in = null;
            byte[] b = bo.toByteArray();
            String s = new String(b, "UTF-8");
            if (s.indexOf('\uFFFD') >= 0) {
                try { s = new String(b, "GBK"); } catch (Throwable ignore) { }
            }
            if (s.length() > 0 && s.charAt(0) == '\uFEFF') s = s.substring(1);
            return s;
        } catch (Throwable e) {
            android.util.Log.e("dafeizhu", "txtRead fail", e);
            return "";
        } finally {
            try { if (in != null) in.close(); } catch (Throwable ignore) { }
        }
    }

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

    /** 打开 Agent2API 面板（设置里那个入口）。 */
    @JavascriptInterface
    public void openA2A() {
        web.post(new Runnable() {
            @Override public void run() {
                try {
                    android.content.Intent i = new android.content.Intent(ctx, A2aActivity.class);
                    i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(i);
                } catch (Throwable e) {
                    android.widget.Toast.makeText(ctx, "打不开面板", android.widget.Toast.LENGTH_SHORT).show();
                }
            }
        });
    }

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
    public void homeVideoDim(final float alpha) {
        if (ctx instanceof RoomWebActivity) ((RoomWebActivity) ctx).homeVideoDim(alpha);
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

    /** 客厅舞台收起后，音乐胶囊要回来。 */
    @JavascriptInterface
    public void stageVisible(final boolean v) {
        NowPlaying.stageVisible = v;
        IslandService.ensure(ctx);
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
        android.util.Log.i("dafeizhu", "bridge enter " + id + " " + safeUrl(url));
        if (!targetAllowed(url)) { fail(id, "blocked target"); return; }
        pool.execute(() -> {
            String payload;
            try {
                payload = fetch(url, headersJson);
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "http fail " + safeUrl(url), e);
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
        android.util.Log.i("dafeizhu", "bridge post " + id + " " + safeUrl(url));
        if (!targetAllowed(url)) { fail(id, "blocked target"); return; }
        if (body != null && body.length() > MAX_REQUEST_BYTES) { fail(id, "request too large"); return; }
        pool.execute(() -> {
            String payload;
            try {
                payload = post(url, headersJson, body);
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "post fail " + safeUrl(url), e);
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
            android.util.Log.i("dafeizhu", "post " + code + " " + safeUrl(url));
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
                android.util.Log.i("dafeizhu", "http " + code + " " + safeUrl(url));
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
        return new String(readBytes(in), "UTF-8");
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        return readBytes(in, MAX_BODY_BYTES);
    }

    /** 读到 max 字节即中止：超出直接抛，避免单响应把进程内存吃穿。 */
    private static byte[] readBytes(InputStream in, int max) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(Math.min(65536, Math.max(1024, max / 4)));
        byte[] buf = new byte[65536];
        long total = 0;
        try {
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > max) throw new java.io.IOException("response too large (> " + max + " bytes)");
                bo.write(buf, 0, n);
            }
        } finally {
            try { in.close(); } catch (Throwable ignored) { }
        }
        return bo.toByteArray();
    }

    /* ───────── 书源 JS 兼容层用的同步 HTTP ─────────
       JS 规则里 java.ajax() 是同步语义，网页 fetch 是异步，没法直接等价。
       放到 JS 桥里做：桥方法在 JavaBridge 线程执行，阻塞的只是 JS，
       UI 线程该画还画，不会像同步 XHR 那样把整页冻住。*/
    @JavascriptInterface
    public String httpSync(String url, String method, String body, String headersJson, int timeoutMs) {
        if (!targetAllowed(url)) return "\u0001ERR:blocked target";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(Math.min(Math.max(timeoutMs, 1500), 15000));
            c.setReadTimeout(Math.min(Math.max(timeoutMs, 1500), 20000));
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            c.setRequestProperty("Accept", "*/*");
            c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
            String cookie = null;
            if (headersJson != null && headersJson.length() > 1) {
                try {
                    JSONObject h = new JSONObject(headersJson);
                    Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = h.optString(k, "");
                        if (k == null || k.length() == 0 || v == null || v.length() == 0) continue;
                        if ("cookie".equalsIgnoreCase(k)) { cookie = v; continue; }
                        if ("content-type".equalsIgnoreCase(k)) c.setRequestProperty("Content-Type", v);
                        else c.setRequestProperty(k, v);
                    }
                } catch (Exception ignored) { }
            }
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            boolean post = "POST".equalsIgnoreCase(method);
            if (post) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                if (c.getRequestProperty("Content-Type") == null)
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] data = (body == null ? "" : body).getBytes("UTF-8");
                c.setFixedLengthStreamingMode(data.length);
                java.io.OutputStream os = c.getOutputStream();
                os.write(data);
                os.flush();
                os.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            if (in == null) return "\u0001ERR:http " + code;
            byte[] raw = readBytes(in);
            String cs = "utf-8";
            String ct = c.getContentType();
            if (ct != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("charset\\s*=\\s*[\"']?([\\w-]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(ct);
                if (m.find()) cs = m.group(1);
            }
            return new String(raw, cs);
        } catch (Throwable e) {
            return "\u0001ERR:" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* 带响应头的同步请求：书源 JS 里 java.get() 要拿 Set-Cookie 之类的头 */
    @JavascriptInterface
    public String httpSyncEx(String url, String method, String body, String headersJson, int timeoutMs) {
        if (!targetAllowed(url)) return "\u0001ERR:blocked target";
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(Math.min(Math.max(timeoutMs, 1500), 15000));
            c.setReadTimeout(Math.min(Math.max(timeoutMs, 1500), 20000));
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent",
                    "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
            c.setRequestProperty("Accept", "*/*");
            String cookie = null;
            if (headersJson != null && headersJson.length() > 1) {
                try {
                    JSONObject h = new JSONObject(headersJson);
                    Iterator<String> it = h.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        String v = h.optString(k, "");
                        if (k == null || k.length() == 0 || v == null || v.length() == 0) continue;
                        if ("cookie".equalsIgnoreCase(k)) { cookie = v; continue; }
                        c.setRequestProperty(k, v);
                    }
                } catch (Exception ignored) { }
            }
            if (cookie != null) c.setRequestProperty("Cookie", cookie);
            if ("POST".equalsIgnoreCase(method)) {
                c.setRequestMethod("POST");
                c.setDoOutput(true);
                if (c.getRequestProperty("Content-Type") == null)
                    c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
                byte[] data = (body == null ? "" : body).getBytes("UTF-8");
                c.setFixedLengthStreamingMode(data.length);
                java.io.OutputStream os = c.getOutputStream();
                os.write(data);
                os.flush();
                os.close();
            }
            int code = c.getResponseCode();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String txt = "";
            if (in != null) {
                byte[] raw = readBytes(in);
                String cs = "utf-8";
                String ct = c.getContentType();
                if (ct != null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern
                            .compile("charset\\s*=\\s*[\"']?([\\w-]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(ct);
                    if (m.find()) cs = m.group(1);
                }
                txt = new String(raw, cs);
            }
            JSONObject out = new JSONObject();
            out.put("code", code);
            out.put("body", txt);
            JSONObject hs = new JSONObject();
            for (java.util.Map.Entry<String, java.util.List<String>> e : c.getHeaderFields().entrySet()) {
                if (e.getKey() == null) continue;
                StringBuilder sb = new StringBuilder();
                for (String v : e.getValue()) {
                    if (sb.length() > 0) sb.append("; ");
                    sb.append(v);
                }
                hs.put(e.getKey(), sb.toString());
            }
            out.put("headers", hs);
            return out.toString();
        } catch (Throwable e) {
            return "\u0001ERR:" + (e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        } finally {
            if (c != null) c.disconnect();
        }
    }

    @JavascriptInterface
    public String md5(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest((s == null ? "" : s).getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** host → 是否公网。DNS 解析有几十毫秒，书源批量搜索会打几百次，必须缓存。 */
    private static final java.util.concurrent.ConcurrentHashMap<String, long[]> HOST_OK =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long HOST_TTL_MS = 10 * 60 * 1000L;

    /** 只放行公网 http(s)：回环、私网、link-local 一律拒绝，避免页面把这里当内网探针。 */
    private static boolean targetAllowed(String url) {
        if (url == null) return false;
        try {
            java.net.URL u = new java.net.URL(url);
            String p = u.getProtocol();
            if (!"http".equalsIgnoreCase(p) && !"https".equalsIgnoreCase(p)) return false;
            String host = u.getHost();
            if (host == null || host.isEmpty()) return false;
            long now = System.currentTimeMillis();
            long[] hit = HOST_OK.get(host);
            if (hit != null && now - hit[1] < HOST_TTL_MS) return hit[0] == 1L;
            boolean ok = true;
            for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress() || addr.isMulticastAddress()) { ok = false; break; }
            }
            HOST_OK.put(host, new long[]{ ok ? 1L : 0L, now });
            if (HOST_OK.size() > 512) HOST_OK.clear();   // 简单有界：超了就整体清空重建
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 日志脱敏：丢掉 query，避免签名/一次性 token 进 logcat。 */
    static String safeUrl(String u) {
        if (u == null) return "-";
        int q = u.indexOf('?');
        String base = q < 0 ? u : u.substring(0, q);
        if (base.length() > 120) base = base.substring(0, 120) + "…";
        return q < 0 ? base : base + "?<redacted>";
    }

    /** 桥调用失败回执：页面拿得到明确原因，不再是静默空串。 */
    private void fail(final String id, final String msg) {
        JSONObject o = new JSONObject();
        try {
            o.put("status", 0);
            o.put("text", "");
            o.put("type", "");
            o.put("err", msg);
        } catch (Exception ignored) { }
        final String js = "window.__dfzHttpDone(" + JSONObject.quote(id) + ","
                + JSONObject.quote(o.toString()) + ")";
        web.post(() -> web.evaluateJavascript(js, null));
    }
}
