package com.wuwu.dafeizhu;

import android.webkit.WebView;

import java.lang.ref.WeakReference;

/**
 * 全应用共享的「正在播放」状态。
 * 两个来源都要往这里写：网页播放器（DFZ.now）和原生 MusicService（MainActivity 的本地音乐）。
 * 灵动岛只读这里，所以不管是哪个页面在放歌，顶部胶囊都能同步。
 */
final class NowPlaying {

    static String title = "";
    static String artist = "";
    static boolean playing = false;
    static int pos = 0;
    static int dur = 0;
    static boolean web = false;          // true = 网页 <audio> 在放，控制命令要转给页面
    static long at = 0;
    static String artUrl = "";           // 当前曲目封面地址（空则退回应用图标）
    static volatile boolean pageOpen = false;   // 音乐页的播放卡是否展开
    static volatile boolean stageVisible = true; // 客厅舞台是否在前台（隐藏后胶囊要回来）
    static volatile boolean fg = false;         // 本应用是否在前台

    /** 前台且播放页展开时，页面自己有整套控件，顶部胶囊让位；App 退到后台就照常显示。 */
    static boolean suppressed() { return pageOpen && fg && stageVisible; }

    static Runnable onChange;
    static WeakReference<WebView> webRef = new WeakReference<>(null);

    private NowPlaying() {}

    static void push(String t, String a, boolean p, int ps, int d, boolean fromWeb) {
        title = t == null ? "" : t;
        artist = a == null ? "" : a;
        playing = p;
        pos = Math.max(0, ps);
        dur = Math.max(0, d);
        web = fromWeb;
        at = System.currentTimeMillis();
        Runnable cb = onChange;
        if (cb != null) cb.run();
    }

    /** 状态还有效吗：有歌，且不是很久没更新过（页面被销毁后自动过期）。 */
    static boolean alive() {
        if (title == null || title.isEmpty()) return false;
        long age = System.currentTimeMillis() - at;
        return playing ? age < 15000 : age < 15 * 60 * 1000;
    }

    /** 页面被隐藏后 setInterval 会被节流：由原生每秒敲一下，位置和胶囊状态才不会过期。 */
    static void ping() {
        if (!web) return;
        WebView w = webRef.get();
        if (w == null) return;
        w.evaluateJavascript("(function(){try{window.__dfzMusicTick&&window.__dfzMusicTick()}catch(e){}})()", null);
    }

    static void toggle() { cmd("toggle"); }
    static void next() { cmd("next"); }
    static void prev() { cmd("prev"); }

    static void cmd(String what) {
        if (web) {
            WebView w = webRef.get();
            if (w != null) {
                w.evaluateJavascript("(function(){try{"
                        + "if(window.__dfzMusicCmd){window.__dfzMusicCmd('" + what + "')}"
                        + "else if(window.__dfzIsland){window.__dfzIsland('" + what + "')}"
                        + "}catch(e){}})()", null);
            }
            return;
        }
        switch (what) {
            case "toggle": MusicService.toggle(); break;
            case "next": MusicService.nextTrack(); break;
            case "prev": MusicService.prevTrack(); break;
        }
    }
}
