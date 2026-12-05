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
                    o.put("i", idx);
                    if (txt.length() > 0) o.put("text", txt.length() > 120 ? txt.substring(0, 120) : txt);
                    if (desc.length() > 0) o.put("desc", desc.length() > 80 ? desc.substring(0, 80) : desc);
                    o.put("cls", shortCls(String.valueOf(n.getClassName())));
                    o.put("box", new JSONArray().put(r.left).put(r.top).put(r.right).put(r.bottom));
                    if (clickable) o.put("tap", 1);
                    if (editable) o.put("input", 1);
                    if (scrollable) o.put("scroll", 1);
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
        try {
            out.put("ok", true);
            out.put("pkg", pk);
            out.put("win", shortCls(win));
            out.put("size", new JSONArray().put(sw).put(sh));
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
}
