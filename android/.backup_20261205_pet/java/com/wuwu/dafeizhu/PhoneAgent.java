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

    private static JSONObject exec(Context ctx, String method, JSONObject a) throws Exception {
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
                int idx = a.has("i") ? a.optInt("i", -1) : acc.findText(a.optString("target", ""));
                if (idx < 0) return err("先点一下输入框，或给出控件序号");
                boolean ok = acc.setText(idx, a.optString("text", ""));
                o.put("ok", ok);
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
                boolean ok = acc.key(a.optString("name", "back"));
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
                o.put("ok", true);
                o.put("pkg", hit.activityInfo.packageName);
                o.put("name", String.valueOf(hit.loadLabel(pm)));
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
