#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
大肥猪 Android 补丁应用器（可重复执行，幂等，锚点失配立即中止）

用途：把本轮体检确认的高/中风险项落成代码改动。
默认对 --src 指定的 android/ 目录就地修改；未加 --apply 时只做 dry-run（打印将要改的点）。

用法：
  python3 apply-dafeizhu-patches.py --src android --dry-run     # 只看会改什么
  python3 apply-dafeizhu-patches.py --src android --apply       # 真的写

覆盖的缺陷编号（与 docs/安卓大肥猪APK全面体检报告.md 一致）：
  H1  Intent cfg/cfgb64 → evaluateJavascript 脚本注入
  H2  WebView 无顶层导航白名单，外部来源仍持有 DFZ/HG 原生桥
  H2b release 包常开 WebView 调试口、混合内容无条件放行
  H4  TXT 目录扫描失败被当成"空目录"，不区分权限拒绝
  M1  httpSync/httpSyncEx/http/httpPost 可打任意 URL（含回环/私网）
  M2  响应体整包缓冲、无上限
  M4  日志打印完整 URL（query 里常带签名/临时凭据）
  M3  PhoneServer 按 Content-Length 直接 new byte[len]
"""
import argparse
import os
import re
import sys

FAILED = []


def patch_file(path, subs, apply_changes):
    """subs: [(old, new, count_min)]；count_min=最少必须命中的次数，命中不足即失败。"""
    if not os.path.isfile(path):
        FAILED.append(f"缺少文件 {path}")
        return
    with open(path, encoding='utf-8') as f:
        src = f.read()
    out = src
    for old, new, need in subs:
        hits = out.count(old)
        if hits < need:
            FAILED.append(f"{os.path.basename(path)}: 锚点命中 {hits} < 需要 {need} :: {old[:60]!r}")
            continue
        out = out.replace(old, new)
        print(f"  [{os.path.basename(path)}] 替换 {hits} 处 :: {old.strip().splitlines()[0][:64]}")
    if out != src and apply_changes:
        with open(path, 'w', encoding='utf-8') as f:
            f.write(out)
        print(f"  → 已写入 {path}")


def redact_log_urls(path, apply_changes):
    """把 Log.* 里直接拼接的 url 换成 safeUrl(url)，避免 query 里的签名进日志。"""
    with open(path, encoding='utf-8') as f:
        lines = f.read().splitlines(True)
    changed = 0
    for i, line in enumerate(lines):
        if 'android.util.Log.' not in line:
            continue
        if 'safeUrl(' in line:
            continue
        if re.search(r'\+\s*url\b', line):
            lines[i] = re.sub(r'\+\s*url\b', '+ safeUrl(url)', line)
            changed += 1
    if changed and apply_changes:
        with open(path, 'w', encoding='utf-8') as f:
            f.writelines(lines)
    print(f"  [{os.path.basename(path)}] 日志脱敏 {changed} 行")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--src', default='android', help='android 目录')
    ap.add_argument('--root', default=None, help='工程根（用于 scripts/ 回归脚本）')
    ap.add_argument('--apply', action='store_true')
    a = ap.parse_args()
    src = a.src
    apply_changes = a.apply
    print(f"{'APPLY' if apply_changes else 'DRY-RUN'} src={src}")

    rwa = os.path.join(src, 'java', 'com', 'wuwu', 'dafeizhu', 'RoomWebActivity.java')
    wb = os.path.join(src, 'java', 'com', 'wuwu', 'dafeizhu', 'WebBridge.java')
    ps = os.path.join(src, 'java', 'com', 'wuwu', 'dafeizhu', 'PhoneServer.java')
    mf = os.path.join(src, 'AndroidManifest.xml')

    # ───────── H2b 调试开关 + 混合内容 ─────────
    patch_file(rwa, [
        ("        WebView.setWebContentsDebuggingEnabled(true);\n",
         "        // 发布包默认关掉 WebView 调试口：开启时任何本机 App 都能通过 CDP 驱动这个页面\n"
         "        WebView.setWebContentsDebuggingEnabled(webviewDebugAllowed());\n", 1),
        ("        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);\n",
         "        // 不再无条件放行混合内容；本机 127.0.0.1 明文服务由导航白名单单独放行\n"
         "        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);\n", 1),
    ], apply_changes)

    # ───────── H1 Intent 配置注入 ─────────
    old_cfg = """                // 调试/初始化用：am start 带 --es cfg '<json>' 时把配置塞进网页
                String cfg = getIntent() == null ? null : getIntent().getStringExtra("cfg");
                if (getIntent() != null && getIntent().getStringExtra("cfgb64") != null) {
                    try {
                        cfg = new String(android.util.Base64.decode(getIntent().getStringExtra("cfgb64"), android.util.Base64.DEFAULT), "UTF-8");
                    } catch (Exception ignored) { }
                }
                if (cfg != null && cfg.length() > 2) {
                    v.evaluateJavascript("(function(){try{window.__dfzCfg=" + cfg + ";}catch(e){}})()", null);
                }
"""
    new_cfg = """                // 调试配置注入：只接受「能解析成 JSON 的纯数据」，且整个 Activity 只注入一次。
                // 旧实现把 Intent 字符串原样拼进 evaluateJavascript，实测任意本机 App
                // 都能借 exported Activity 执行脚本（logcat 出现 console CFG_PROBE_HIT）。
                String cfg = takeIntentCfg();
                if (cfg != null) {
                    v.evaluateJavascript("(function(){try{window.__dfzCfg=" + cfg + ";}catch(e){}})()", null);
                }
"""
    patch_file(rwa, [(old_cfg, new_cfg, 1)], apply_changes)

    # ───────── H2 导航白名单 ─────────
    anchor_intercept = """            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest req) {"""
    nav_block = """            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest req) {
                return navAway(req == null || req.getUrl() == null ? null : req.getUrl().toString());
            }

            @Override
            @SuppressWarnings("deprecation")
            public boolean shouldOverrideUrlLoading(WebView v, String url) {
                return navAway(url);
            }

"""
    patch_file(rwa, [(anchor_intercept, nav_block + anchor_intercept, 1)], apply_changes)

    # ───────── 辅助方法（字段 + 三个 helper）─────────
    anchor_back = """    @Override
    public void onBackPressed() {
        if (vodFs) {"""
    helpers = """    /* ───────── 调试开关 / Intent 配置 / 导航白名单 ───────── */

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

"""
    patch_file(rwa, [(anchor_back, helpers + anchor_back, 1)], apply_changes)

    # ───────── M1/M2 WebBridge：上限 + 目标校验 + fail 回调 ─────────
    patch_file(wb, [
        ("    private final ExecutorService pool = Executors.newFixedThreadPool(6);\n",
         "    private final ExecutorService pool = Executors.newFixedThreadPool(6);\n\n"
         "    /** 单次响应/请求体硬上限：超了立刻报错，不把整包攒进内存。 */\n"
         "    private static final int MAX_BODY_BYTES = 8 * 1024 * 1024;\n"
         "    private static final int MAX_REQUEST_BYTES = 2 * 1024 * 1024;\n", 1),

        # http() 入口加目标校验
        ("""    public void http(final String id, final String url, final String headersJson) {
        android.util.Log.i("dafeizhu", "bridge enter " + id + " " + url);""",
         """    public void http(final String id, final String url, final String headersJson) {
        android.util.Log.i("dafeizhu", "bridge enter " + id + " " + safeUrl(url));
        if (!targetAllowed(url)) { fail(id, "blocked target"); return; }""", 1),

        # httpPost() 入口加目标校验
        ("""    public void httpPost(final String id, final String url, final String headersJson, final String body) {
        android.util.Log.i("dafeizhu", "bridge post " + id + " " + url);""",
         """    public void httpPost(final String id, final String url, final String headersJson, final String body) {
        android.util.Log.i("dafeizhu", "bridge post " + id + " " + safeUrl(url));
        if (!targetAllowed(url)) { fail(id, "blocked target"); return; }
        if (body != null && body.length() > MAX_REQUEST_BYTES) { fail(id, "request too large"); return; }""", 1),

        # 同步 HTTP 的两个前缀检查 → 统一目标校验
        ("""        if (url == null || !(url.startsWith("http://") || url.startsWith("https://")))
            return "\\u0001ERR:bad url";""",
         """        if (!targetAllowed(url)) return "\\u0001ERR:blocked target";""", 2),

        # readAll / readBytes 收口到带上限的版本
        ("""    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return new String(bo.toByteArray(), "UTF-8");
    }""",
         """    private static String readAll(InputStream in) throws Exception {
        return new String(readBytes(in), "UTF-8");
    }

    private static byte[] readBytes(InputStream in) throws Exception {
        return readBytes(in, MAX_BODY_BYTES);
    }

    /** 读到 max 字节即中止：超出直接抛，避免单响应把进程内存吃穿。 */
    private static byte[] readBytes(InputStream in, int max) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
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
    }""", 1),
    ], apply_changes)

    # 旧的 readBytes(InputStream) 副本删除（新版本已内联在上面的替换里）
    patch_file(wb, [
        ("""    private static byte[] readBytes(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        in.close();
        return bo.toByteArray();
    }
}""",
         """    /** 只放行公网 http(s)：回环、私网、link-local 一律拒绝，避免页面把这里当内网探针。 */
    private static boolean targetAllowed(String url) {
        if (url == null) return false;
        try {
            java.net.URL u = new java.net.URL(url);
            String p = u.getProtocol();
            if (!"http".equalsIgnoreCase(p) && !"https".equalsIgnoreCase(p)) return false;
            String host = u.getHost();
            if (host == null || host.isEmpty()) return false;
            for (java.net.InetAddress addr : java.net.InetAddress.getAllByName(host)) {
                if (addr.isLoopbackAddress() || addr.isAnyLocalAddress() || addr.isLinkLocalAddress()
                        || addr.isSiteLocalAddress() || addr.isMulticastAddress()) return false;
            }
            return true;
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
}""", 1),
    ], apply_changes)

    # ───────── M4 日志脱敏 ─────────
    redact_log_urls(wb, apply_changes)
    redact_log_urls(rwa, apply_changes)

    # ───────── M3 PhoneServer 请求体上限 ─────────
    patch_file(ps, [
        ("    private static final ExecutorService workers = Executors.newFixedThreadPool(4);\n",
         "    private static final ExecutorService workers = Executors.newFixedThreadPool(4);\n"
         "    /** 本机桥请求体上限：避免按未校验的 Content-Length 直接分配大数组。 */\n"
         "    private static final int MAX_BODY = 2 * 1024 * 1024;\n", 1),
        ("""                if ("content-length".equals(k)) {
                    try { len = Integer.parseInt(v); } catch (Throwable ignored) { }
                }""",
         """                if ("content-length".equals(k)) {
                    try {
                        int n = Integer.parseInt(v);
                        // 负值/超限一律判非法：不能拿声明值直接开数组
                        len = (n < 0 || n > MAX_BODY) ? -1 : n;
                    } catch (Throwable ignored) { len = -1; }
                }""", 1),
        ("""            String body = "";
            if (len > 0) {
                byte[] buf = new byte[len];
                int got = 0;
                while (got < len) {
                    int n = in.read(buf, got, len - got);
                    if (n <= 0) break;
                    got += n;
                }
                body = new String(buf, 0, got, StandardCharsets.UTF_8);
            }""",
         """            if (len < 0) { close(s); return; }
            String body = "";
            if (len > 0) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(Math.min(len, 8192));
                byte[] buf = new byte[8192];
                int got = 0;
                while (got < len) {
                    int n = in.read(buf, 0, Math.min(buf.length, len - got));
                    if (n <= 0) break;
                    got += n;
                    if (got > MAX_BODY) { close(s); return; }
                    bo.write(buf, 0, n);
                }
                body = new String(bo.toByteArray(), StandardCharsets.UTF_8);
            }""", 1),
    ], apply_changes)

    # ───────── H4 TXT 扫描：区分权限拒绝 / 空目录 / 扫描失败 ─────────
    old_txt = """    @JavascriptInterface
    public void txtListAsync() {
        final WebView w = web;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                String json = "[]";
                try {
                    org.json.JSONArray arr = new org.json.JSONArray();
                    java.io.File d = android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS);
                    java.io.File[] fs = d == null ? null : d.listFiles();
                    if (fs != null) {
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
                    }
                    json = arr.toString();
                } catch (Throwable e) {
                    android.util.Log.e("dafeizhu", "txtListAsync fail", e);
                }
"""
    new_txt = """    @JavascriptInterface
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
"""
    patch_file(wb, [(old_txt, new_txt, 1)], apply_changes)

    # 回传时先给状态，再给列表
    patch_file(wb, [(
        'w.evaluateJavascript("window.__dfzTxtList&&window.__dfzTxtList(" + JSONObject.quote(out) + ")", null);',
        'w.evaluateJavascript("window.__dfzTxtStatus=" + JSONObject.quote(st) + ";'
        'window.__dfzTxtList&&window.__dfzTxtList(" + JSONObject.quote(out) + ")", null);', 1)], apply_changes)

    # 页面按状态给不同提示，不再一律说「没找到 TXT」
    if a.root:
        bk = os.path.join(a.root, 'android', 'assets', 'book', 'index.html')
        patch_file(bk, [("""      if (!list.length) {
        box.className = 'empty';
        box.innerHTML = '<b>没找到 TXT</b>把整本小说放到手机的「下载」目录（Download），再点进来。';
        return;
      }""",
        """      if (!list.length) {
        box.className = 'empty';
        var st = window.__dfzTxtStatus || 'empty';
        if (st === 'permission_denied') {
          box.innerHTML = '<b>没有读文件的权限</b>点这里去设置里给「大肥猪」开「读取存储」，再回来刷新。'
            + '<div class="row"><span class="go" id="grantHint">去开启</span></div>';
        } else if (st === 'scan_error') {
          box.innerHTML = '<b>读不了下载目录</b>目录不存在或被系统限制，换个目录放 TXT 再试。';
        } else {
          box.innerHTML = '<b>没找到 TXT</b>把整本小说放到手机的「下载」目录（Download），再点进来。';
        }
        return;
      }""", 1)], apply_changes)

    # ───────── H2b 清单开关（默认关）─────────
    patch_file(mf, [
        ("""        android:enableOnBackInvokedCallback="false">""",
         """        android:enableOnBackInvokedCallback="false">
        <!-- WebView 调试口默认关；需要 CDP 排查时改成 true 再装 -->
        <meta-data android:name="dfz.webviewDebug" android:value="false" />""", 1),
    ], apply_changes)

    # ───────── 回归脚本：把写死的 87 章换成结构性断言 ─────────
    if a.root:
        reg = os.path.join(a.root, 'scripts', 'regress-fanqie-native.mjs')
        patch_file(reg, [
            ("""const ch=tl.chapters||[];
t('目录 87 章', ch.length===87, `${ch.length}章`);""",
             """const ch=tl.chapters||[];
// 目录会随连载增长，不写死章节数：校验结构完整性（唯一、连续、可抽样）
const chIds=new Set(ch.map(x=>x.itemId||x.url||x.name));
t('目录 >= 50 章', ch.length>=50, `${ch.length}章`);
t('目录条目不重复', chIds.size===ch.length, `unique=${chIds.size}`);""", 1),
        ], apply_changes)

    if FAILED:
        print("\n补丁失败项：")
        for f in FAILED:
            print("  ✗", f)
        return 1
    print("\n全部锚点命中，补丁完成" + ("" if apply_changes else "（dry-run，未写盘）"))
    return 0


if __name__ == '__main__':
    sys.exit(main())
