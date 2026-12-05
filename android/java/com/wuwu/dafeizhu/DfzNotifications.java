package com.wuwu.dafeizhu;

import android.app.Notification;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 读通知：Agent 用它取验证码、看谁发来消息。只在本机内存里留最近 60 条。 */
public class DfzNotifications extends NotificationListenerService {
    public static DfzNotifications I;
    private static final int KEEP = 60;
    private static final List<String> buf = new ArrayList<>();

    @Override public void onListenerConnected() {
        I = this;
        try { refresh(); } catch (Exception ignored) { }
    }

    @Override public void onListenerDisconnected() { I = null; }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        if (sbn == null) return;
        try { push(sbn); } catch (Exception ignored) { }
    }

    private void refresh() {
        StatusBarNotification[] all = getActiveNotifications();
        if (all == null) return;
        for (StatusBarNotification s : all) {
            try { push(s); } catch (Exception ignored) { }
        }
    }

    private static synchronized void push(StatusBarNotification sbn) {
        String pkg = sbn.getPackageName();
        if ("com.wuwu.dafeizhu".equals(pkg)) return;
        Notification n = sbn.getNotification();
        if (n == null) return;
        Bundle e = n.extras;
        if (e == null) return;
        String title = str(e.getCharSequence(Notification.EXTRA_TITLE));
        String text = str(e.getCharSequence(Notification.EXTRA_BIG_TEXT));
        if (text.length() == 0) text = str(e.getCharSequence(Notification.EXTRA_TEXT));
        if (text.length() == 0) {
            CharSequence[] lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES);
            if (lines != null && lines.length > 0) {
                StringBuilder sb = new StringBuilder();
                for (CharSequence c : lines) { if (sb.length() > 0) sb.append(" / "); sb.append(str(c)); }
                text = sb.toString();
            }
        }
        if (title.length() == 0 && text.length() == 0) return;
        long t = sbn.getPostTime();
        // 同一条重复推送（更新进度之类）覆盖旧的
        for (int i = buf.size() - 1; i >= 0 && i >= buf.size() - 12; i--) {
            try {
                JSONObject o = new JSONObject(buf.get(i));
                if (o.optString("pkg").equals(pkg) && o.optString("title").equals(title)) { buf.remove(i); }
            } catch (Exception ignored) { }
        }
        JSONObject o = new JSONObject();
        try {
            o.put("pkg", pkg);
            o.put("app", label(pkg));
            o.put("title", cut(title, 60));
            o.put("text", cut(text, 300));
            o.put("t", t);
        } catch (Exception ignored) { }
        buf.add(o.toString());
        while (buf.size() > KEEP) buf.remove(0);
    }

    private static String label(String pkg) {
        try {
            android.content.pm.PackageManager pm = I != null ? I.getPackageManager() : null;
            if (pm == null) return pkg;
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Exception e) { return pkg; }
    }

    private static String str(CharSequence c) { return c == null ? "" : c.toString().trim(); }

    private static String cut(String s, int n) { return s.length() > n ? s.substring(0, n) : s; }

    public static boolean ready() { return I != null; }

    private static long lastRebind = 0;

    /** 进程被杀后系统不一定马上重连，喊一声让它回来。 */
    public static void ensure(Context ctx) {
        if (I != null || ctx == null) return;
        long now = System.currentTimeMillis();
        if (now - lastRebind < 5000) return;
        lastRebind = now;
        try {
            requestRebind(new android.content.ComponentName(ctx, DfzNotifications.class));
        } catch (Throwable ignored) { }
    }

    /** 最近的通知，新的在前；kw 非空时按标题/正文包含过滤。 */
    public static JSONArray list(int max, String kw) {
        JSONArray arr = new JSONArray();
        String k = kw == null ? "" : kw.replace(" ", "");
        synchronized (DfzNotifications.class) {
            for (int i = buf.size() - 1; i >= 0 && arr.length() < max; i--) {
                try {
                    JSONObject o = new JSONObject(buf.get(i));
                    if (k.length() > 0) {
                        String hay = (o.optString("title") + o.optString("text") + o.optString("app")).replace(" ", "");
                        if (!hay.contains(k)) continue;
                    }
                    arr.put(o);
                } catch (Exception ignored) { }
            }
        }
        return arr;
    }

    public static Intent settingsIntent() {
        Intent i = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }
}
