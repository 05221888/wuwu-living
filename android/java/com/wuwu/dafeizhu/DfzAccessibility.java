package com.wuwu.dafeizhu;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Bitmap;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** 手机 Agent 的手：无障碍服务。读界面、点、滑、输入、返回。 */
public class DfzAccessibility extends AccessibilityService {
    public static volatile DfzAccessibility I;

    private volatile String pkg = "";
    private volatile String win = "";
    private final List<AccessibilityNodeInfo> nodes = new ArrayList<>();
    private final List<String> keys = new ArrayList<>();   // 与 nodes 对齐的稳定键（界面轻微位移不变）
    private int sw = 1080, sh = 2400;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        I = this;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        sw = dm.widthPixels;
        sh = dm.heightPixels;
        android.util.Log.i("dafeizhu", "a11y connected " + sw + "x" + sh);
    }

    @Override
    public void onDestroy() {
        if (I == this) I = null;
        super.onDestroy();
    }

    @Override
    public void onInterrupt() { }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent e) {
        if (e == null) return;
        try {
            if (e.getEventType() == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                if (e.getPackageName() != null) pkg = e.getPackageName().toString();
                CharSequence c = e.getClassName();
                if (c != null) win = c.toString();
            }
        } catch (Exception ignored) { }
    }

    public static boolean ready() { return I != null; }

    public int width() { return sw; }
    public int height() { return sh; }
    public String curPkg() { return pkg; }

    /** 当前界面摘要：只留有文字 / 可点 / 可输入的节点，带序号供后续按序号操作。 */
    public synchronized JSONObject dump(int cap) {
        // WebView 的无障碍树偶尔要等一拍才长出来，只有壳节点时重试
        JSONObject r = dumpOnce(cap);
        for (int k = 0; k < 3 && onlyShell(r); k++) {
            try { Thread.sleep(220); } catch (Exception ignored) { }
            r = dumpOnce(cap);
        }
        return r;
    }

    private static boolean onlyShell(JSONObject o) {
        try {
            if (o == null || !o.optBoolean("ok")) return false;
            JSONArray a = o.optJSONArray("nodes");
            if (a == null) return false;
            if (a.length() == 0) return true;
            if (a.length() > 1) return false;
            JSONObject n = a.optJSONObject(0);
            if (n == null) return false;
            boolean noText = n.optString("text", "").length() == 0 && n.optString("desc", "").length() == 0;
            return noText && "WebView".equals(n.optString("cls", ""));
        } catch (Exception e) { return false; }
    }

    private JSONObject dumpOnce(int cap) {
        JSONObject out = new JSONObject();
        nodes.clear();
        keys.clear();
        AccessibilityNodeInfo root = null;
        try { root = getRootInActiveWindow(); } catch (Exception ignored) { }
        if (root == null) {
            try { out.put("ok", false); out.put("err", "读不到界面（可能当前没有可读窗口）"); } catch (Exception ignored) { }
            return out;
        }
        JSONArray arr = new JSONArray();
        ArrayList<AccessibilityNodeInfo> queue = new ArrayList<>();
        queue.add(root);
        int guard = 0;
        while (!queue.isEmpty() && nodes.size() < cap && guard < 3000) {
            guard++;
            AccessibilityNodeInfo n = queue.remove(0);
            if (n == null) continue;
            CharSequence t = n.getText();
            CharSequence d = n.getContentDescription();
            String txt = t == null ? "" : t.toString().trim();
            String desc = d == null ? "" : d.toString().trim();
            boolean clickable = n.isClickable();
            boolean editable = n.isEditable() || "android.widget.EditText".equals(String.valueOf(n.getClassName()));
            boolean scrollable = n.isScrollable();
            boolean has = txt.length() > 0 || desc.length() > 0;
            if (has || clickable || editable) {
                Rect r = new Rect();
                n.getBoundsInScreen(r);
                JSONObject o = new JSONObject();
                int idx = nodes.size();
                nodes.add(n);
                try {
                    String cls = shortCls(String.valueOf(n.getClassName()));
                    String rid = "";
                    try { rid = n.getViewIdResourceName(); } catch (Throwable ignored) { }
                    if (rid == null) rid = "";
                    String k = keyOf(cls, rid, txt, desc, r, sw, sh);
                    keys.add(k);
                    o.put("i", idx);
                    o.put("k", k);
                    if (txt.length() > 0) o.put("text", txt.length() > 120 ? txt.substring(0, 120) : txt);
                    if (desc.length() > 0) o.put("desc", desc.length() > 80 ? desc.substring(0, 80) : desc);
                    if (rid.length() > 0) o.put("rid", rid);
                    o.put("cls", cls);
                    o.put("box", new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom));
                    // vis=0 的多半是被弹窗/浮层挡住的：模型可以据此避开
                    o.put("vis", n.isVisibleToUser() ? 1 : 0);
                    if (clickable) o.put("tap", 1);
                    if (editable) o.put("input", 1);
                    if (scrollable) o.put("scroll", 1);
                    if (n.isFocused()) o.put("focus", 1);
                    if (n.isChecked()) o.put("checked", 1);
                    if (n.isSelected()) o.put("sel", 1);
                } catch (Exception ignored) { }
                arr.put(o);
            }
            int cnt = n.getChildCount();
            for (int k = 0; k < cnt; k++) {
                try {
                    AccessibilityNodeInfo c = n.getChild(k);
                    if (c != null) queue.add(c);
                } catch (Exception ignored) { }
            }
        }
        String pk = pkg;
        if (pk == null || pk.length() == 0) {
            try { pk = String.valueOf(root.getPackageName()); } catch (Exception ignored) { }
        }
        String h = hashOf(arr, pk);
        try {
            out.put("ok", true);
            out.put("pkg", pk);
            out.put("win", shortCls(win));
            out.put("size", new JSONArray().put(sw).put(sh));
            out.put("hash", h);
            // 有焦点输入框 ≈ 键盘弹着（比找 input_method 窗口可靠）
            boolean kb = false;
            for (int i = 0; i < nodes.size(); i++) {
                AccessibilityNodeInfo n = nodes.get(i);
                if (n != null && n.isFocused() && (n.isEditable()
                        || "EditText".equals(shortCls(String.valueOf(n.getClassName()))))) { kb = true; break; }
            }
            out.put("kb", kb ? 1 : 0);
            out.put("n", arr.length());
            out.put("nodes", arr);
        } catch (Exception ignored) { }
        return out;
    }

    private static String shortCls(String c) {
        if (c == null) return "";
        int i = c.lastIndexOf('.');
        return i >= 0 ? c.substring(i + 1) : c;
    }

    public boolean tap(int x, int y) {
        Path p = new Path();
        p.moveTo(x, y);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, 60)).build();
        return dispatchGesture(g, null, null);
    }

    public boolean swipe(int x1, int y1, int x2, int y2, int ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(80, ms))).build();
        return dispatchGesture(g, null, null);
    }

    /** 按 dump 里的序号点：先试自身，再往上找可点的祖先。 */
    public synchronized boolean clickIndex(int idx) {
        if (idx < 0 || idx >= nodes.size()) return false;
        AccessibilityNodeInfo n = nodes.get(idx);
        if (n == null) return false;
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true;
            cur = cur.getParent();
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.width() > 0) return tap(r.centerX(), r.centerY());
        return false;
    }

    public synchronized int findText(String kw) {
        if (kw == null || kw.length() == 0) return -1;
        String k = kw.replace(" ", "");
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo n = nodes.get(i);
            if (n == null) continue;
            CharSequence t = n.getText(), d = n.getContentDescription();
            String a = t == null ? "" : t.toString().replace(" ", "");
            String b = d == null ? "" : d.toString().replace(" ", "");
            if (a.equals(k) || b.equals(k)) return i;
        }
        for (int i = 0; i < nodes.size(); i++) {
            AccessibilityNodeInfo n = nodes.get(i);
            if (n == null) continue;
            CharSequence t = n.getText(), d = n.getContentDescription();
            String a = t == null ? "" : t.toString().replace(" ", "");
            String b = d == null ? "" : d.toString().replace(" ", "");
            if (a.contains(k) || b.contains(k)) return i;
        }
        return -1;
    }

    /** 往 dump 序号对应的输入框写文字。 */
    public synchronized boolean setText(int idx, String text) {
        if (idx < 0 || idx >= nodes.size()) return false;
        AccessibilityNodeInfo n = nodes.get(idx);
        if (n == null) return false;
        AccessibilityNodeInfo target = n;
        for (int i = 0; i < 4 && target != null && !target.isEditable(); i++) target = target.getParent();
        if (target == null) return false;
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text);
        return target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
    }

    public boolean key(String name) {
        int a;
        switch (name == null ? "" : name) {
            case "home": a = GLOBAL_ACTION_HOME; break;
            case "back": a = GLOBAL_ACTION_BACK; break;
            case "recents": a = GLOBAL_ACTION_RECENTS; break;
            case "notifications": a = GLOBAL_ACTION_NOTIFICATIONS; break;
            case "settings": a = GLOBAL_ACTION_QUICK_SETTINGS; break;
            default: return false;
        }
        return performGlobalAction(a);
    }

    /** 截当前屏，返回 data:image/jpeg;base64（系统 30+ 才有该 API）。 */
    public String shot(int maxW) {
        if (Build.VERSION.SDK_INT < 30) return null;
        final CountDownLatch latch = new CountDownLatch(1);
        final String[] res = new String[1];
        final int wcap = maxW <= 0 ? 640 : maxW;
        try {
            takeScreenshot(android.view.Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult r) {
                    try {
                        Bitmap bm = Bitmap.wrapHardwareBuffer(r.getHardwareBuffer(), r.getColorSpace());
                        if (bm != null) {
                            int w = bm.getWidth(), h = bm.getHeight();
                            float s = w > wcap ? (float) wcap / w : 1f;
                            Bitmap small = Bitmap.createScaledBitmap(bm, Math.max(1, (int) (w * s)), Math.max(1, (int) (h * s)), true);
                            ByteArrayOutputStream bo = new ByteArrayOutputStream();
                            small.compress(Bitmap.CompressFormat.JPEG, 72, bo);
                            res[0] = "data:image/jpeg;base64," + android.util.Base64.encodeToString(bo.toByteArray(), android.util.Base64.NO_WRAP);
                        }
                    } catch (Throwable ignored) { }
                    latch.countDown();
                }

                @Override
                public void onFailure(int code) { latch.countDown(); }
            });
            latch.await(4, TimeUnit.SECONDS);
        } catch (Throwable e) {
            return null;
        }
        return res[0];
    }

    /* ══════════ Agent 基础设施：稳定键 / 快照 / 手势 / 滚动 / 条件等待 ══════════ */

    /** 稳定键：类名+资源id+文字+描述+量化后的位置。位置按屏幕各分 100 档，轻微位移不变。 */
    private static String keyOf(String cls, String rid, String text, String desc, Rect r, int w, int h) {
        int qw = Math.max(1, w), qh = Math.max(1, h);
        String raw = (cls == null ? "" : cls) + "|" + (rid == null ? "" : rid) + "|"
                + (text == null ? "" : text) + "|" + (desc == null ? "" : desc) + "|"
                + (r.left * 100 / qw) + "," + (r.top * 100 / qh) + ","
                + (r.right * 100 / qw) + "," + (r.bottom * 100 / qh);
        return sha1(raw).substring(0, 6);
    }

    private static String sha1(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable e) { return "000000"; }
    }

    /** 整屏指纹：点完拿它比一下就知道界面到底变没变。 */
    private static String hashOf(JSONArray arr, String pk) {
        try {
            java.util.ArrayList<String> all = new java.util.ArrayList<>();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                all.add(o.optString("cls") + "|" + o.optString("text") + "|" + o.optString("desc")
                        + "|" + o.optString("box"));
            }
            java.util.Collections.sort(all);
            StringBuilder sb = new StringBuilder(pk == null ? "" : pk);
            for (String x : all) sb.append('#').append(x);
            return sha1(sb.toString()).substring(0, 8);
        } catch (Throwable e) { return "00000000"; }
    }

    /** 便宜的「变没变」探测：只回 hash / 节点数 / 包名。 */
    public synchronized JSONObject snapshot() {
        JSONObject r = dumpOnce(120);
        JSONObject o = new JSONObject();
        try {
            o.put("ok", r.optBoolean("ok"));
            o.put("hash", r.optString("hash", ""));
            o.put("n", r.optInt("n", 0));
            o.put("pkg", r.optString("pkg", ""));
        } catch (Exception ignored) { }
        return o;
    }

    /** 一次拿全这一屏：树 + 可选截图 + 键盘/焦点。 */
    public JSONObject observe(int cap, boolean withShot, int shotW) {
        JSONObject r = dump(cap);
        if (withShot) {
            String img = shot(shotW);
            try {
                if (img != null) r.put("shot", img);
                else r.put("shotErr", "截图不可用");
            } catch (Exception ignored) { }
        }
        return r;
    }

    /** 按稳定键点：内部重新 dump，键还在就点它；不在返回 stale，让模型重新看。 */
    public synchronized JSONObject clickKey(String key, String text) {
        JSONObject o = new JSONObject();
        JSONObject d = dumpOnce(120);
        try {
            o.put("ok", false);
            o.put("stale", false);
            o.put("hash", d.optString("hash", ""));
        } catch (Exception ignored) { }
        int idx = -1;
        if (key != null && key.length() > 0) idx = keys.indexOf(key);
        if (idx < 0 && text != null && text.length() > 0) idx = findText(text);
        if (idx < 0 || idx >= nodes.size()) {
            try { o.put("stale", true); o.put("hint", "界面变了，这个控件已经不在原位，重新看一屏"); } catch (Exception ignored) { }
            return o;
        }
        AccessibilityNodeInfo n = nodes.get(idx);
        if (n == null) {
            try { o.put("stale", true); } catch (Exception ignored) { }
            return o;
        }
        boolean ok = false;
        String used = "tap";
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { ok = true; used = i == 0 ? "node" : "parent"; break; }
            cur = cur.getParent();
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (!ok && r.width() > 0) {
            int x = r.left + r.width() / 4 + (int) (Math.random() * Math.max(1, r.width() / 2));
            int y = r.top + r.height() / 4 + (int) (Math.random() * Math.max(1, r.height() / 2));
            ok = tap(x, y);
            used = "coord";
        }
        try {
            o.put("ok", ok);
            o.put("used", used);
            o.put("i", idx);
            if (r.width() > 0) o.put("box", new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom));
        } catch (Exception ignored) { }
        if (ok) {
            try { Thread.sleep(120); } catch (Exception ignored) { }
        }
        return o;
    }

    public synchronized boolean longClickIndex(int idx) {
        if (idx < 0 || idx >= nodes.size()) return false;
        AccessibilityNodeInfo n = nodes.get(idx);
        if (n == null) return false;
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 5 && cur != null; i++) {
            if (cur.isLongClickable() && cur.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)) return true;
            cur = cur.getParent();
        }
        Rect r = new Rect();
        n.getBoundsInScreen(r);
        if (r.width() <= 0) return false;
        return swipe(r.centerX(), r.centerY(), r.centerX(), r.centerY(), 650);
    }

    public boolean doubleTap(int x, int y) {
        if (!tap(x, y)) return false;
        try { Thread.sleep(80); } catch (Exception ignored) { }
        return tap(x, y);
    }

    public boolean drag(int x1, int y1, int x2, int y2, int ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        p.lineTo(x2, y2);
        GestureDescription g = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(p, 0, Math.max(500, ms))).build();
        return dispatchGesture(g, null, null);
    }

    /** 按方向滚一屏：优先用容器的滚动动作（不会误点卡片），找不到容器再滑手指。 */
    public boolean scrollScreen(String dir, float dist, String containerText) {
        AccessibilityNodeInfo box = null;
        if (containerText != null && containerText.length() > 0) {
            int i = findText(containerText);
            if (i >= 0 && i < nodes.size()) {
                AccessibilityNodeInfo n = nodes.get(i);
                for (int k = 0; k < 5 && n != null && !n.isScrollable(); k++) n = n.getParent();
                if (n != null && n.isScrollable()) box = n;
            }
        }
        if (box == null) {
            for (int i = 0; i < nodes.size(); i++) {
                AccessibilityNodeInfo n = nodes.get(i);
                if (n != null && n.isScrollable() && n.isVisibleToUser()) { box = n; break; }
            }
        }
        boolean up = "up".equals(dir);
        boolean left = "left".equals(dir);
        if (box != null) {
            int act = (up || left) ? AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD;
            if (box.performAction(act)) return true;
        }
        int cx = sw / 2, cy = sh / 2;
        float d = Math.max(0.2f, Math.min(0.9f, dist <= 0 ? 0.65f : dist));
        if (up) return swipe(cx, (int) (sh * (0.5f + d / 2)), cx, (int) (sh * (0.5f - d / 2)), 260);
        if ("down".equals(dir)) return swipe(cx, (int) (sh * (0.5f - d / 2)), cx, (int) (sh * (0.5f + d / 2)), 260);
        if (left) return swipe((int) (sw * (0.5f + d / 2)), cy, (int) (sw * (0.5f - d / 2)), cy, 260);
        return swipe((int) (sw * (0.5f - d / 2)), cy, (int) (sw * (0.5f + d / 2)), cy, 260);
    }

    /** 在列表里找文字：边滚边找，最多 max 屏。 */
    public synchronized JSONObject scrollTo(String text, String dir, int max) {
        JSONObject o = new JSONObject();
        int limit = Math.max(1, Math.min(12, max));
        for (int k = 0; k <= limit; k++) {
            dumpOnce(120);
            int idx = findText(text);
            if (idx >= 0) {
                try {
                    o.put("ok", true);
                    o.put("found", true);
                    o.put("tries", k);
                    o.put("scrolls", k);
                    o.put("i", idx);
                    AccessibilityNodeInfo f = nodes.get(idx);
                    if (f != null) {
                        Rect fr = new Rect();
                        f.getBoundsInScreen(fr);
                        if (fr.width() > 0) {
                            o.put("x", fr.centerX());
                            o.put("y", fr.centerY());
                            o.put("box", new JSONArray().put(fr.left).put(fr.top).put(fr.right).put(fr.bottom));
                        }
                    }
                } catch (Exception ignored) { }
                return o;
            }
            if (k == limit) break;
            scrollScreen(dir == null || dir.length() == 0 ? "up" : dir, 0.62f, null);
            try { Thread.sleep(320); } catch (Exception ignored) { }
        }
        try { o.put("ok", true); o.put("found", false); o.put("tries", limit); o.put("scrolls", limit); } catch (Exception ignored) { }
        return o;
    }

    /** 清空并写入，返回写完后输入框里的真实文字（回读校验）。 */
    public synchronized JSONObject typeInto(int idx, String text, boolean clear) {
        JSONObject o = new JSONObject();
        if (idx < 0 || idx >= nodes.size()) return o;
        AccessibilityNodeInfo n = nodes.get(idx);
        if (n == null) return o;
        AccessibilityNodeInfo target = n;
        for (int i = 0; i < 4 && target != null && !target.isEditable(); i++) target = target.getParent();
        if (target == null) return o;
        try {
            o.put("before", target.getText() == null ? "" : target.getText().toString());
        } catch (Exception ignored) { }
        target.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        try { Thread.sleep(60); } catch (Exception ignored) { }
        if (clear) {
            Bundle cb = new Bundle();
            cb.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "");
            target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, cb);
            try { Thread.sleep(40); } catch (Exception ignored) { }
        }
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text == null ? "" : text);
        boolean ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        try {
            o.put("ok", ok);
            o.put("after", target.getText() == null ? "" : target.getText().toString());
        } catch (Exception ignored) { }
        return o;
    }

    /** 回车：API 30+ 用 IME_ENTER，否则点「搜索/发送/完成」。 */
    public boolean enter() {
        AccessibilityNodeInfo root = null;
        try { root = getRootInActiveWindow(); } catch (Exception ignored) { }
        if (root != null) {
            java.util.ArrayList<AccessibilityNodeInfo> q = new java.util.ArrayList<>();
            q.add(root);
            int guard = 0;
            while (!q.isEmpty() && guard++ < 800) {
                AccessibilityNodeInfo n = q.remove(0);
                if (n == null) continue;
                if (n.isFocused() && n.isEditable()) {
                    if (Build.VERSION.SDK_INT >= 30) {
                        try {
                            if (n.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.getId())) return true;
                        } catch (Throwable ignored) { }
                    }
                }
                for (int i = 0; i < n.getChildCount(); i++) {
                    try { AccessibilityNodeInfo c = n.getChild(i); if (c != null) q.add(c); } catch (Exception ignored) { }
                }
            }
        }
        int i = findText("搜索");
        if (i < 0) i = findText("发送");
        if (i < 0) i = findText("完成");
        return i >= 0 && clickIndex(i);
    }

    /** 条件等待：等文字出现 / 消失 / 界面稳定。比盲等 sleep 稳得多。 */
    public JSONObject waitFor(JSONArray anyOf, JSONArray noneOf, String pkgWant,
                              boolean stable, long timeoutMs, long interval) {
        long t0 = System.currentTimeMillis();
        long to = Math.max(500, Math.min(30000, timeoutMs));
        long iv = Math.max(120, Math.min(1200, interval));
        String lastHash = "";
        int same = 0;
        String hit = null;
        while (System.currentTimeMillis() - t0 < to) {
            JSONObject d = dumpOnce(90);
            String pk = d.optString("pkg", "");
            String hash = d.optString("hash", "");
            boolean anyOk = anyOf == null || anyOf.length() == 0;
            if (anyOf != null) {
                for (int i = 0; i < anyOf.length(); i++) {
                    String want = anyOf.optString(i, "");
                    if (want.length() > 0 && findText(want) >= 0) { anyOk = true; hit = want; break; }
                }
            }
            boolean noneOk = true;
            if (noneOf != null) {
                for (int i = 0; i < noneOf.length(); i++) {
                    String no = noneOf.optString(i, "");
                    if (no.length() > 0 && findText(no) >= 0) { noneOk = false; break; }
                }
            }
            boolean pkgOk = pkgWant == null || pkgWant.length() == 0 || pkgWant.equals(pk);
            if (hash.equals(lastHash)) same++; else { same = 0; lastHash = hash; }
            boolean stableOk = !stable || same >= 1;
            if (anyOk && noneOk && pkgOk && stableOk) {
                JSONObject o = new JSONObject();
                try {
                    o.put("ok", true); o.put("hit", hit); o.put("pkg", pk);
                    o.put("waited", System.currentTimeMillis() - t0); o.put("stable", stableOk);
                    o.put("hash", hash);
                } catch (Exception ignored) { }
                return o;
            }
            try { Thread.sleep(iv); } catch (Exception ignored) { }
        }
        JSONObject o = new JSONObject();
        try {
            o.put("ok", false); o.put("waited", System.currentTimeMillis() - t0);
            o.put("hash", lastHash); o.put("hint", "等到超时也没等到");
        } catch (Exception ignored) { }
        return o;
    }

    /** 当前前台应用（包名 + 简单类名）。 */
    public String[] currentApp() {
        String p = pkg;
        String w = win;
        return new String[]{p == null ? "" : p, w == null ? "" : w};
    }

}
