package com.wuwu.dafeizhu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.PixelFormat;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.WindowManager;

/**
 * 灵动岛常驻服务：系统层三件套
 * ① TYPE_APPLICATION_OVERLAY 悬浮窗，压在状态栏/挖孔那一条，App 退后台也挂在最上层；
 * ② MediaSession：锁屏、通知栏、耳机线控、蓝牙按键都走这里控制播放；
 * ③ 前台服务 + MediaStyle 通知，进程不会被系统随手回收。
 */
public class IslandService extends Service {

    private static final String CH = "dafeizhu-island";
    private static final int NID = 9;
    private static final long IDLE_STOP_MS = 30 * 60 * 1000L;

    static final String ACT_PREV = "com.wuwu.dafeizhu.island.PREV";
    static final String ACT_TOGGLE = "com.wuwu.dafeizhu.island.TOGGLE";
    static final String ACT_NEXT = "com.wuwu.dafeizhu.island.NEXT";

    private WindowManager wm;
    private MusicIsland island;
    private WindowManager.LayoutParams lp;
    private MediaSession session;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private long emptySince;
    private String metaKey = "";
    private String artUrl = "";
    private Bitmap art;
    private final java.util.HashMap<String, Bitmap> artCache = new java.util.HashMap<>();
    private final java.util.concurrent.ExecutorService pool =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    static void ensure(Context c) {
        try {
            Intent i = new Intent(c, IslandService.class);
            if (Build.VERSION.SDK_INT >= 26) c.startForegroundService(i);
            else c.startService(i);
        } catch (Throwable ignored) {}
    }

    @Override public void onCreate() {
        super.onCreate();
        channel();
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        makeSession();
        notifyForeground();
        ui.post(tick);
    }

    private void channel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel c = new NotificationChannel(CH, "灵动岛", NotificationManager.IMPORTANCE_LOW);
        c.setShowBadge(false);
        c.setSound(null, null);
        nm.createNotificationChannel(c);
    }

    /** 系统媒体会话：锁屏 / 通知栏 / 蓝牙 / 耳机按键的控制入口。 */
    private void makeSession() {
        try {
            session = new MediaSession(this, "dafeizhu");
            session.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS
                    | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
            session.setCallback(new MediaSession.Callback() {
                @Override public void onPlay() { act(ACT_TOGGLE); }
                @Override public void onPause() { act(ACT_TOGGLE); }
                @Override public void onSkipToNext() { act(ACT_NEXT); }
                @Override public void onSkipToPrevious() { act(ACT_PREV); }
                @Override public void onStop() {}
            });
            session.setActive(true);
        } catch (Throwable ignored) {}
    }

    private void act(String what) {
        if (ACT_NEXT.equals(what)) NowPlaying.next();
        else if (ACT_PREV.equals(what)) NowPlaying.prev();
        else NowPlaying.toggle();
        ui.postDelayed(this::refreshMeta, 200);
    }

    private PendingIntent pi(String action) {
        Intent i = new Intent(this, IslandService.class).setAction(action);
        return PendingIntent.getService(this, action.hashCode() & 0xffff, i,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Notification.Builder builder() {
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        b.setSmallIcon(getApplicationInfo().icon)
                .setContentTitle(NowPlaying.title.isEmpty() ? "灵动岛已开启" : NowPlaying.title)
                .setContentText(NowPlaying.title.isEmpty() ? "播放音乐时显示在屏幕顶部" : NowPlaying.artist)
                .setOngoing(true)
                .setShowWhen(false)
                .setContentIntent(PendingIntent.getActivity(this, 0,
                        new Intent(this, RoomWebActivity.class),
                        PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT))
                .addAction(android.R.drawable.ic_media_previous, "上一首", pi(ACT_PREV))
                .addAction(NowPlaying.playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        NowPlaying.playing ? "暂停" : "播放", pi(ACT_TOGGLE))
                .addAction(android.R.drawable.ic_media_next, "下一首", pi(ACT_NEXT));
        if (art != null) b.setLargeIcon(art);
        if (session != null) {
            try {
                b.setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
            } catch (Throwable ignored) {}
        }
        return b;
    }

    private void notifyForeground() {
        try {
            Notification n = builder().build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NID, n);
            }
        } catch (Throwable t) {
            try { startForeground(NID, new Notification()); } catch (Throwable ignored) {}
        }
    }

    /** 把歌名/进度同步到系统媒体会话与通知；关键字段变了才重建通知。 */
    private void refreshMeta() {
        if (session != null) {
            try {
                if (!metaKey.startsWith(NowPlaying.title + "|" + NowPlaying.artist)) {
                    MediaMetadata.Builder mb = new MediaMetadata.Builder()
                            .putString(MediaMetadata.METADATA_KEY_TITLE, NowPlaying.title)
                            .putString(MediaMetadata.METADATA_KEY_ARTIST, NowPlaying.artist)
                            .putLong(MediaMetadata.METADATA_KEY_DURATION, NowPlaying.dur);
                    if (art != null) {
                        mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
                        mb.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
                    }
                    session.setMetadata(mb.build());
                }
                int st = NowPlaying.playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
                session.setPlaybackState(new PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                                | PlaybackState.ACTION_SKIP_TO_PREVIOUS)
                        .setState(st, NowPlaying.pos, NowPlaying.playing ? 1f : 0f)
                        .build());
            } catch (Throwable ignored) {}
        }
        String key = NowPlaying.title + "|" + NowPlaying.artist + "|" + NowPlaying.playing;
        if (!key.equals(metaKey)) {
            metaKey = key;
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.notify(NID, builder().build());
            } catch (Throwable ignored) {}
        }
    }

    private int statusBarHeight() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : Ui.dp(this, 45);
    }

    /** 封面变了就下载并塞进媒体会话；下载失败就退回应用图标（系统默认）。 */
    private void refreshArt() {
        String u = NowPlaying.artUrl == null ? "" : NowPlaying.artUrl;
        if (u.equals(artUrl)) return;
        artUrl = u;
        art = artCache.get(u);
        metaKey = "";
        if (art != null || u.isEmpty()) { refreshMeta(); return; }
        final String url = u;
        pool.execute(() -> {
            Bitmap b = download(url);
            ui.post(() -> {
                if (!url.equals(artUrl)) return;
                if (b != null) {
                    artCache.put(url, b);
                    art = b;
                }
                metaKey = "";
                refreshMeta();
            });
        });
    }

    private static Bitmap download(String url) {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("User-Agent", "Mozilla/5.0");
            java.io.InputStream in = c.getInputStream();
            Bitmap raw = BitmapFactory.decodeStream(in);
            in.close();
            if (raw == null) return null;
            int side = Math.min(raw.getWidth(), raw.getHeight());
            Bitmap sq = Bitmap.createBitmap(raw, (raw.getWidth() - side) / 2,
                    (raw.getHeight() - side) / 2, side, side);
            return Bitmap.createScaledBitmap(sq, 512, 512, true);
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private boolean canOverlay() {
        if (Build.VERSION.SDK_INT < 23) return true;
        try { return Settings.canDrawOverlays(this); } catch (Throwable t) { return false; }
    }

    private void addIsland() {
        if (island != null || wm == null || !canOverlay()) return;
        lp = new WindowManager.LayoutParams(
                Ui.dp(this, 208), Ui.dp(this, 42),
                Build.VERSION.SDK_INT >= 26
                        ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.y = statusBarHeight() + Ui.dp(this, 6);   // 紧贴状态栏下沿，不挡时间/信号
        try {
            island = new MusicIsland(this, wm, lp);
            wm.addView(island, lp);
        } catch (Throwable t) {
            island = null;
        }
    }

    private void removeIsland() {
        if (island == null) return;
        try { wm.removeView(island); } catch (Throwable ignored) {}
        island = null;
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            refreshArt();
            refreshMeta();   // 界面交给系统：MediaSession 一活，HyperOS 自己出灵动岛/媒体卡
            if (NowPlaying.alive()) {
                emptySince = 0;
            } else {
                if (emptySince == 0) emptySince = System.currentTimeMillis();
                else if (System.currentTimeMillis() - emptySince > IDLE_STOP_MS) {
                    removeIsland();
                    stopSelf();
                    return;
                }
            }
            ui.postDelayed(this, 500);
        }
    };

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (ACT_PREV.equals(a)) act(ACT_PREV);
        else if (ACT_NEXT.equals(a)) act(ACT_NEXT);
        else if (ACT_TOGGLE.equals(a)) act(ACT_TOGGLE);
        return START_STICKY;
    }

    @Override public void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        pool.shutdownNow();
        removeIsland();
        try { if (session != null) { session.setActive(false); session.release(); } } catch (Throwable ignored) {}
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
