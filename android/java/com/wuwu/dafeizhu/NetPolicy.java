package com.wuwu.dafeizhu;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

/**
 * 视频房的「网络：仅 Wi‑Fi / Wi‑Fi + 流量」策略。
 *
 * 之前这个开关只存在网页 localStorage，原生播放器、红果下载和搜索都不认，
 * 结果就是「在推荐页设了仅 Wi‑Fi，点进别的页/播放器照样跑流量」。
 * 现在网页和原生共用 dfz.net_mode，所有视频房出口都走这里判断。
 */
final class NetPolicy {
    static final String PREF = "dfz";
    static final String KEY = "net_mode";
    static final String AUTO = "auto";
    static final String WIFI = "wifi";

    private static Context APP;

    private NetPolicy() { }

    static synchronized void init(Context c) {
        if (APP == null && c != null) APP = c.getApplicationContext();
    }

    private static SharedPreferences pref(Context c) {
        return (c == null ? APP : c).getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    /** auto = Wi‑Fi + 流量；wifi = 仅 Wi‑Fi。默认 auto，和旧网页一致。 */
    static String mode(Context c) {
        try {
            String m = pref(c).getString(KEY, AUTO);
            return WIFI.equals(m) ? WIFI : AUTO;
        } catch (Throwable t) {
            return AUTO;
        }
    }

    static String mode() {
        return APP == null ? AUTO : mode(APP);
    }

    static void setMode(Context c, String m) {
        try {
            pref(c).edit().putString(KEY, WIFI.equals(m) ? WIFI : AUTO).apply();
        } catch (Throwable ignored) { }
    }

    /** wifi / ethernet / mobile / none / other / unknown。 */
    static String type(Context c) {
        try {
            ConnectivityManager cm = (ConnectivityManager) c.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "unknown";
            Network n = cm.getActiveNetwork();
            if (n == null) return "none";
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            if (caps == null) return "unknown";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "wifi";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "ethernet";
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return "mobile";
            return "other";
        } catch (Throwable t) {
            return "unknown";
        }
    }

    static String type() {
        return APP == null ? "unknown" : type(APP);
    }

    /**
     * 仅拦「移动数据」和明确无网。无网时本来也播不了，直接按策略拦住，
     * 比放行后报一个看不懂的 HTTP 错误清楚；unknown/other（旧壳、VPN）放行。
     */
    static boolean allowed(Context c) {
        if (c == null) return true;
        if (!WIFI.equals(mode(c))) return true;
        String t = type(c);
        return !("mobile".equals(t) || "none".equals(t));
    }

    static boolean allowed() {
        return APP == null || allowed(APP);
    }

    static boolean isWifi(Context c) {
        String t = type(c);
        return "wifi".equals(t) || "ethernet".equals(t);
    }
}
