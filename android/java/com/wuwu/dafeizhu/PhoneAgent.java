package com.wuwu.dafeizhu;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 手机 Agent 的工具桥：网页发指令，这里落到无障碍/系统 API，结果回传网页。 */
public class PhoneAgent {
    private static final ExecutorService pool = Executors.newSingleThreadExecutor();
    private static final Handler main = new Handler(Looper.getMainLooper());

    public static void call(final WebView web, final Context ctx, final String cid, final String method, final String argsJson) {
        pool.execute(() -> {
            JSONObject args;
            try { args = new JSONObject(argsJson == null || argsJson.length() == 0 ? "{}" : argsJson); }
            catch (Exception e) { args = new JSONObject(); }
            JSONObject res;
            try {
                res = exec(ctx, method, args);
            } catch (Throwable t) {
                res = new JSONObject();
                try { res.put("ok", false); res.put("err", String.valueOf(t.getMessage())); } catch (Exception ignored) { }
            }
            final String js = "window.__paDone(" + JSONObject.quote(cid) + "," + JSONObject.quote(res.toString()) + ")";
            main.post(() -> web.evaluateJavascript(js, null));
        });
    }

    /**
     * 给本地 HTTP 桥（PhoneServer）用的同步入口：没有 WebView，直接返回结果。
     * 和 call() 共用一把锁，避免网页 agent 和 DSH 同时操作屏幕。
     */
    public static JSONObject handle(Context ctx, String method, String argsJson) {
        JSONObject args;
        try { args = new JSONObject(argsJson == null || argsJson.length() == 0 ? "{}" : argsJson); }
        catch (Exception e) { args = new JSONObject(); }
        try {
            return exec(ctx.getApplicationContext(), method, args);
        } catch (Throwable t) {
            JSONObject res = new JSONObject();
            try { res.put("ok", false); res.put("err", String.valueOf(t.getMessage())); } catch (Exception ignored) { }
            return res;
        }
    }

    private static synchronized JSONObject exec(Context ctx, String method, JSONObject a) throws Exception {
        JSONObject o = new JSONObject();
        DfzAccessibility acc = DfzAccessibility.I;
        switch (method == null ? "" : method) {
            case "pet": {
                boolean on = a.optBoolean("on", true);
                boolean can = Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(ctx);
                android.content.SharedPreferences sp = ctx.getSharedPreferences("dfz", 0);
                if (on && !can) {
                    o.put("ok", true); o.put("on", false); o.put("perm", false);
                    return o;
                }
                sp.edit().putBoolean("pet_on", on).apply();
                Intent it = new Intent(ctx, PetService.class);
                try {
                    if (on) {
                        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(it);
                        else ctx.startService(it);
                    } else {
                        it.putExtra("stop", true);
                        ctx.startService(it);
                    }
                } catch (Exception e) {
                    o.put("ok", false); o.put("err", String.valueOf(e.getMessage()));
                    return o;
                }
                o.put("ok", true); o.put("on", on); o.put("perm", true);
                return o;
            }
            case "petsize": {
                int sz = a.optInt("size", 84);
                PetService.setSize(ctx, sz);
                o.put("ok", true);
                o.put("size", Math.max(52, Math.min(108, sz)));
                return o;
            }
            case "appwin": {
                String pkg = a.optString("pkg", "");
                boolean ok = PetLauncher.openInWindow(ctx, pkg, "R");
                o.put("ok", ok);
                return o;
            }
            case "petforce": {
                int st = a.optInt("state", 0);
                boolean quad = a.optBoolean("quad", true);
                PetService.force(st, quad);
                o.put("ok", true);
                return o;
            }
            case "petstate": {
                o.put("ok", true);
                o.put("on", PetService.running());
                o.put("perm", Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(ctx));
                int sz = PetService.currentSize();
                if (sz <= 0) sz = ctx.getSharedPreferences("dfz", 0).getInt("pet_size", 88);
                o.put("size", sz);
                return o;
            }
            case "petperm": {
                try {
                    Intent pi = new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + ctx.getPackageName()));
                    pi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    ctx.startActivity(pi);
                    o.put("ok", true);
                } catch (Exception e) {
                    o.put("ok", false); o.put("err", "打不开授权页");
                }
                return o;
            }
            case "status": {
                o.put("ok", true);
                o.put("connected", acc != null);
                o.put("notif", DfzNotifications.ready());
                o.put("api", Build.VERSION.SDK_INT);
                o.put("model", Build.MODEL);
                o.put("brand", Build.BRAND);
                if (acc != null) {
                    o.put("pkg", acc.curPkg());
                    o.put("w", acc.width());
                    o.put("h", acc.height());
                }
                return o;
            }
            case "dump": {
                if (acc == null) return err("无障碍服务没开");
                return acc.dump(a.optInt("cap", 90));
            }
            case "observe": {
                if (acc == null) return err("无障碍服务没开");
                JSONObject r = acc.observe(a.optInt("cap", 90), a.optBoolean("shot", false), a.optInt("w", 620));
                String[] ca = acc.currentApp();
                try { r.put("pkg", ca[0]); r.put("win", ca[1]); } catch (Exception ignored) { }
                return r;
            }
            case "snapshot": {
                if (acc == null) return err("无障碍服务没开");
                return acc.snapshot();
            }
            case "wait_for": {
                if (acc == null) return err("无障碍服务没开");
                JSONArray any = a.optJSONArray("any_of");
                JSONArray none = a.optJSONArray("none_of");
                if (any == null && a.optString("for", "").length() > 0) any = new JSONArray().put(a.optString("for"));
                return acc.waitFor(any, none, a.optString("pkg", ""), a.optBoolean("stable", true),
                        a.optLong("timeout", 8000), a.optLong("interval", 260));
            }
            case "click_key": {
                if (acc == null) return err("无障碍服务没开");
                return acc.clickKey(a.optString("k", ""), a.optString("text", ""));
            }
            case "long_click": {
                if (acc == null) return err("无障碍服务没开");
                boolean ok;
                if (a.has("x")) ok = acc.swipe(a.optInt("x"), a.optInt("y"), a.optInt("x"), a.optInt("y"),
                        a.optInt("ms", 650));
                else {
                    int idx = a.has("i") ? a.optInt("i", -1) : acc.findText(a.optString("text", ""));
                    ok = idx >= 0 && acc.longClickIndex(idx);
                }
                o.put("ok", ok);
                return o;
            }
            case "double_tap": {
                if (acc == null) return err("无障碍服务没开");
                o.put("ok", acc.doubleTap(a.optInt("x"), a.optInt("y")));
                return o;
            }
            case "drag": {
                if (acc == null) return err("无障碍服务没开");
                int x1 = a.optInt("x1"), y1 = a.optInt("y1"), x2 = a.optInt("x2"), y2 = a.optInt("y2");
                String from = a.optString("from", ""), to = a.optString("to", "");
                if (from.length() > 0 && to.length() > 0) {
                    JSONObject d = acc.dump(120);
                    JSONArray ns = d.optJSONArray("nodes");
                    x1 = -1;
                    if (ns != null) for (int i = 0; i < ns.length(); i++) {
                        JSONObject n = ns.optJSONObject(i);
                        if (n == null) continue;
                        String t = n.optString("text", "") + n.optString("desc", "");
                        JSONArray b = n.optJSONArray("box");
                        if (b == null) continue;
                        if (x1 < 0 && t.contains(from)) { x1 = (b.optInt(0) + b.optInt(2)) / 2; y1 = (b.optInt(1) + b.optInt(3)) / 2; }
                        if (t.contains(to)) { x2 = (b.optInt(0) + b.optInt(2)) / 2; y2 = (b.optInt(1) + b.optInt(3)) / 2; }
                    }
                    if (x1 < 0) return err("没找到拖拽起点「" + from + "」");
                }
                o.put("ok", acc.drag(x1, y1, x2, y2, a.optInt("ms", 800)));
                return o;
            }
            case "scroll": {
                if (acc == null) return err("无障碍服务没开");
                acc.dump(150);   // 先刷新一次，容器才拿得到
                o.put("ok", acc.scrollScreen(a.optString("dir", "up"),
                        (float) a.optDouble("dist", 0.65), a.optString("container", "")));
                return o;
            }
            case "scroll_to": {
                if (acc == null) return err("无障碍服务没开");
                return acc.scrollTo(a.optString("text", ""), a.optString("dir", "up"), a.optInt("max", 6));
            }
            case "current_app": {
                o.put("ok", true);
                String pkgc = "";
                String win = "";
                if (acc != null) { String[] ca = acc.currentApp(); pkgc = ca[0]; win = ca[1]; }
                o.put("pkg", pkgc);
                o.put("win", win);
                try {
                    PackageManager pm = ctx.getPackageManager();
                    o.put("label", String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkgc, 0))));
                } catch (Throwable ignored) { }
                return o;
            }
            case "stop_app": {
                String pk = a.optString("pkg", "");
                if (pk.length() == 0 && acc != null) pk = acc.currentApp()[0];
                if (pk.length() == 0) return err("不知道要关哪个应用");
                try {
                    android.app.ActivityManager am = (android.app.ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    am.killBackgroundProcesses(pk);
                    o.put("ok", true);
                } catch (Throwable t) {
                    if (acc != null) acc.key("home");
                    o.put("ok", true);
                    o.put("hint", "没权限强杀，已退回桌面");
                }
                return o;
            }
            case "tap": {
                if (acc == null) return err("无障碍服务没开");
                boolean ok = acc.tap(a.optInt("x"), a.optInt("y"));
                o.put("ok", ok);
                return o;
            }
            case "click": {
                if (acc == null) return err("无障碍服务没开");
                boolean ok;
                if (a.has("i")) ok = acc.clickIndex(a.optInt("i", -1));
                else {
                    int idx = acc.findText(a.optString("text", ""));
                    ok = idx >= 0 && acc.clickIndex(idx);
                }
                o.put("ok", ok);
                if (!ok) o.put("err", "没找到能点的控件");
                return o;
            }
            case "input": {
                if (acc == null) return err("无障碍服务没开");
                acc.dump(150);   // 重新看一屏：按 k / i / target 都能落到当前这棵树
                int idx = -1;
                String k = a.optString("k", "");
                if (k.length() > 0) {
                    JSONObject d = acc.dump(150);
                    JSONArray ns = d.optJSONArray("nodes");
                    if (ns != null) for (int i = 0; i < ns.length(); i++) {
                        JSONObject n = ns.optJSONObject(i);
                        if (n != null && k.equals(n.optString("k", ""))) { idx = i; break; }
                    }
                }
                if (idx < 0 && a.has("i")) idx = a.optInt("i", -1);
                if (idx < 0) idx = acc.findText(a.optString("target", ""));
                if (idx < 0) return err("先点一下输入框，或给出控件 key/序号");
                String want = a.optString("text", "");
                boolean clear = a.optBoolean("clear", false);
                JSONObject typed = acc.typeInto(idx, want, clear);
                boolean ok = typed.optBoolean("ok");
                if (ok && a.optBoolean("submit", false)) { try { Thread.sleep(120); acc.enter(); } catch (Exception ignored) { } }
                o.put("ok", ok);
                o.put("before", typed.optString("before", ""));
                o.put("after", typed.optString("after", ""));
                o.put("match", typed.optString("after", "").equals(want));
                if (!ok) o.put("hint", "写入失败：可能不是输入框，先点它一下再试");
                return o;
            }
            case "swipe": {
                if (acc == null) return err("无障碍服务没开");
                boolean ok = acc.swipe(a.optInt("x1"), a.optInt("y1"), a.optInt("x2"), a.optInt("y2"), a.optInt("ms", 260));
                o.put("ok", ok);
                return o;
            }
            case "key": {
                if (acc == null) return err("无障碍服务没开");
                String nm = a.optString("name", "back");
                boolean ok;
                if ("enter".equals(nm) || "search".equals(nm) || "done".equals(nm)) {
                    acc.dump(120);
                    ok = acc.enter();
                } else {
                    ok = acc.key(nm);
                }
                o.put("ok", ok);
                return o;
            }
            case "shot": {
                if (acc == null) return err("无障碍服务没开");
                String data = acc.shot(a.optInt("w", 620));
                if (data == null) return err("这台系统不支持应用内截图（Android 11 以下）");
                o.put("ok", true);
                o.put("image", data);
                return o;
            }
            case "apps": {
                String q = a.optString("q", "").toLowerCase();
                JSONArray arr = new JSONArray();
                PackageManager pm = ctx.getPackageManager();
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String label = String.valueOf(ri.loadLabel(pm));
                    if (q.length() > 0 && !label.toLowerCase().contains(q)) continue;
                    JSONObject x = new JSONObject();
                    x.put("name", label);
                    x.put("pkg", ri.activityInfo.packageName);
                    arr.put(x);
                    if (arr.length() >= 40) break;
                }
                o.put("ok", true);
                o.put("apps", arr);
                return o;
            }
            case "open": {
                String name = a.optString("name", "");
                PackageManager pm = ctx.getPackageManager();
                Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(i, 0);
                ResolveInfo hit = null;
                for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String label = String.valueOf(ri.loadLabel(pm));
                    String pkg = ri.activityInfo.packageName;
                    if (name.equals(label) || name.equals(pkg)) { hit = ri; break; }
                }
                if (hit == null) for (ResolveInfo ri : list) {
                    if (ri.activityInfo == null) continue;
                    String label = String.valueOf(ri.loadLabel(pm));
                    String pkg = ri.activityInfo.packageName;
                    if (label.contains(name) || pkg.contains(name)) { hit = ri; break; }
                }
                if (hit == null) return err("没找到叫「" + name + "」的应用");
                Intent go = new Intent(Intent.ACTION_MAIN);
                go.addCategory(Intent.CATEGORY_LAUNCHER);
                go.setClassName(hit.activityInfo.packageName, hit.activityInfo.name);
                go.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                ctx.startActivity(go);
                long t0 = System.currentTimeMillis();
                boolean front = false;
                if (acc != null && a.optBoolean("wait", true)) {
                    for (int k = 0; k < 24; k++) {           // 最多等 ~7 秒
                        try { Thread.sleep(300); } catch (Exception ignored) { }
                        String pk = acc.currentApp()[0];
                        if (hit.activityInfo.packageName.equals(pk)) { front = true; break; }
                    }
                }
                o.put("ok", true);
                o.put("pkg", hit.activityInfo.packageName);
                o.put("name", String.valueOf(hit.loadLabel(pm)));
                o.put("front", front);
                o.put("ms", System.currentTimeMillis() - t0);
                if (!front && acc != null) o.put("hint", "应用已拉起但前台包名还没切过来，可能被系统拦截或还在启动");
                return o;
            }
            case "a11y_open": {
                Intent i = new Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                o.put("ok", true);
                return o;
            }
            case "url": {
                Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(a.optString("url", "")));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                o.put("ok", true);
                return o;
            }
            case "clipset": {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                cm.setPrimaryClip(ClipData.newPlainText("agent", a.optString("text", "")));
                o.put("ok", true);
                return o;
            }
            case "clipget": {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                String t = "";
                if (cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence c = cm.getPrimaryClip().getItemAt(0).coerceToText(ctx);
                    t = c == null ? "" : c.toString();
                }
                o.put("ok", true);
                o.put("text", t);
                return o;
            }
            case "notifs": {
                if (!DfzNotifications.ready()) {
                    DfzNotifications.ensure(ctx);
                    try { Thread.sleep(600); } catch (Exception ignored) { }
                }
                o.put("ok", true);
                o.put("ready", DfzNotifications.ready());
                JSONArray arr = DfzNotifications.list(a.optInt("max", 8), a.optString("kw", ""));
                o.put("list", arr);
                if (!DfzNotifications.ready()) o.put("hint", "还没开通知读取权限，先点页面上的「开通知」");
                return o;
            }
            case "notif_open": {
                try { ctx.startActivity(DfzNotifications.settingsIntent()); } catch (Exception e) { }
                o.put("ok", true);
                return o;
            }
            case "toast": {
                final String t = a.optString("text", "");
                main.post(() -> android.widget.Toast.makeText(ctx, t, android.widget.Toast.LENGTH_SHORT).show());
                o.put("ok", true);
                return o;
            }
            default:
                return err("不认识的工具：" + method);
        }
    }

    private static JSONObject err(String msg) {
        JSONObject o = new JSONObject();
        try { o.put("ok", false); o.put("err", msg); } catch (Exception ignored) { }
        return o;
    }
}
