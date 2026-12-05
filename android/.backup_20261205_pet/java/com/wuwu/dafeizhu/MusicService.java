package com.wuwu.dafeizhu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

public class MusicService extends Service {

    static final String ACTION_PLAY = "com.wuwu.dafeizhu.PLAY";
    static final String ACTION_TOGGLE = "com.wuwu.dafeizhu.TOGGLE";
    static final String ACTION_NEXT = "com.wuwu.dafeizhu.NEXT";
    static final String ACTION_PREV = "com.wuwu.dafeizhu.PREV";
    static final String ACTION_STOP = "com.wuwu.dafeizhu.STOP";

    private static final String CHANNEL = "dafeizhu-playback";
    private static final int NOTIF_ID = 7;

    static MusicService I;
    static List<MediaItem> pending;
    static int pendingPos;
    static Runnable listener;

    private MediaPlayer mp;
    private final ArrayList<MediaItem> queue = new ArrayList<>();
    private int index = -1;
    private boolean prepared;
    private boolean repeatAll = true;

    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private final Handler handler = new Handler(Looper.getMainLooper());

    static void play(Context ctx, List<MediaItem> list, int pos) {
        pending = new ArrayList<>(list);
        pendingPos = Math.max(0, pos);
        IslandService.ensure(ctx);
        Intent i = new Intent(ctx, MusicService.class).setAction(ACTION_PLAY);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static void send(Context ctx, String action) {
        Intent i = new Intent(ctx, MusicService.class).setAction(action);
        if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
        else ctx.startService(i);
    }

    static MediaItem current() {
        MusicService s = I;
        if (s == null || s.index < 0 || s.index >= s.queue.size()) return null;
        return s.queue.get(s.index);
    }

    static boolean isPlaying() {
        MusicService s = I;
        try {
            return s != null && s.mp != null && s.prepared && s.mp.isPlaying();
        } catch (Exception e) {
            return false;
        }
    }

    static int position() {
        MusicService s = I;
        try {
            return s != null && s.prepared ? s.mp.getCurrentPosition() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    static int duration() {
        MusicService s = I;
        try {
            return s != null && s.prepared ? s.mp.getDuration() : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    static void seek(int ms) {
        MusicService s = I;
        if (s != null && s.prepared) {
            s.mp.seekTo(Math.max(0, ms));
            s.pushState();
        }
    }

    static void toggle() {
        MusicService s = I;
        if (s == null) return;
        s.doToggle();
    }

    static void nextTrack() {
        if (I != null) I.change(1);
    }

    static void prevTrack() {
        if (I != null) I.change(-1);
    }

    static void stopAll() {
        if (I != null) I.stopSelf();
    }

    @Override
    public void onCreate() {
        super.onCreate();
        I = this;
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        channel();
        session = new MediaSession(this, "dafeizhu");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (mp != null) start(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { change(1); }
            @Override public void onSkipToPrevious() { change(-1); }
            @Override public void onSeekTo(long pos) { seek((int) pos); }
        });
        session.setActive(true);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent == null ? null : intent.getAction();
        if (a == null) return START_STICKY;
        switch (a) {
            case ACTION_PLAY:
                if (pending != null && !pending.isEmpty()) {
                    queue.clear();
                    queue.addAll(pending);
                    playIndex(pendingPos);
                    pending = null;
                }
                break;
            case ACTION_TOGGLE: doToggle(); break;
            case ACTION_NEXT: change(1); break;
            case ACTION_PREV: change(-1); break;
            case ACTION_STOP: stopSelf(); break;
        }
        return START_STICKY;
    }

    private void doToggle() {
        if (mp == null) {
            if (!queue.isEmpty()) playIndex(Math.max(0, index));
            return;
        }
        try {
            if (mp.isPlaying()) pause();
            else start();
        } catch (Exception ignored) {}
    }

    private void start() {
        if (mp == null) return;
        try {
            if (!prepared) return;
            requestFocus();
            mp.start();
            startForeground(NOTIF_ID, notification());
            pushState();
            notifyUi();
        } catch (Exception ignored) {}
    }

    private void pause() {
        try {
            if (mp != null && mp.isPlaying()) mp.pause();
            pushState();
            notifyUi();
            if (Build.VERSION.SDK_INT >= 24) stopForeground(false);
        } catch (Exception ignored) {}
    }

    private void playIndex(int i) {
        if (i < 0 || i >= queue.size()) return;
        index = i;
        prepared = false;
        releasePlayer();
        MediaItem item = queue.get(i);
        if ((item.url == null || item.url.isEmpty())
                && item.musicId != null && !item.musicId.isEmpty()) {
            toastLater("正在取播放地址…");
            new Thread(() -> {
                String u = MusicApi.url(item.musicId);
                handler.post(() -> {
                    if (u == null) {
                        toastLater("这首没有播放地址，跳过");
                        change(1);
                        return;
                    }
                    item.url = u;
                    playIndex(i);
                });
            }, "music-url").start();
            return;
        }
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            if (item.url != null && !item.url.isEmpty()) mp.setDataSource(item.url);
            else if (item.uri != null) mp.setDataSource(this, item.uri);
            else mp.setDataSource(item.path);
            mp.setOnPreparedListener(p -> {
                prepared = true;
                start();
                updateMeta();
            });
            mp.setOnCompletionListener(p -> {
                if (repeatAll || index < queue.size() - 1) change(1);
                else { pushState(); notifyUi(); }
            });
            mp.setOnErrorListener((p, what, extra) -> {
                prepared = false;
                toastLater("这首放不了，跳到下一首");
                handler.postDelayed(() -> change(1), 600);
                return true;
            });
            mp.prepareAsync();
            startForeground(NOTIF_ID, notification());
            updateMeta();
            pushState();
            notifyUi();
        } catch (Exception e) {
            toastLater("打不开这个文件");
        }
    }

    private void change(int dir) {
        if (queue.isEmpty()) return;
        int n = queue.size();
        int next = (index + dir + n) % n;
        playIndex(next);
    }

    private void releasePlayer() {
        try {
            if (mp != null) {
                mp.reset();
                mp.release();
            }
        } catch (Exception ignored) {}
        mp = null;
        prepared = false;
    }

    private void requestFocus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                if (focusReq == null) {
                    focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build())
                            .setOnAudioFocusChangeListener(f -> {
                                if (f <= 0 && mp != null) pause();
                            })
                            .build();
                }
                am.requestAudioFocus(focusReq);
            } else {
                am.requestAudioFocus(f -> {
                    if (f <= 0 && mp != null) pause();
                }, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
        } catch (Exception ignored) {}
    }

    private void channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "正在播放",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (nm != null) nm.createNotificationChannel(ch);
        }
    }

    private Notification notification() {
        MediaItem item = current();
        String title = item == null ? "大肥猪" : item.title;
        String sub = item == null ? "" : item.artist;

        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, PlayerActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent prev = PendingIntent.getService(this, 1,
                new Intent(this, MusicService.class).setAction(ACTION_PREV),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent toggle = PendingIntent.getService(this, 2,
                new Intent(this, MusicService.class).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent next = PendingIntent.getService(this, 3,
                new Intent(this, MusicService.class).setAction(ACTION_NEXT),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        boolean playing = isPlaying();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL)
                : new Notification.Builder(this);
        b.setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle(title)
                .setContentText(sub)
                .setContentIntent(open)
                .setOngoing(playing)
                .setOnlyAlertOnce(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "上一首", prev)
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "播放", toggle)
                .addAction(android.R.drawable.ic_media_next, "下一首", next);
        if (Build.VERSION.SDK_INT >= 21) {
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(session.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
        }
        return b.build();
    }

    private void updateMeta() {
        MediaItem item = current();
        if (item == null) return;
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, item.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, item.artist)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, item.duration)
                .build());
    }

    private void pushState() {
        if (session == null) return;
        int state = isPlaying() ? PlaybackState.STATE_PLAYING
                : (mp == null ? PlaybackState.STATE_NONE : PlaybackState.STATE_PAUSED);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(state, position(), 1f)
                .build());
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, notification());
        } catch (Exception ignored) {}
    }

    private void notifyUi() {
        MediaItem it = current();
        if (it != null) {
            NowPlaying.push(it.title, it.artist, isPlaying(), position(), duration(), false);
        }
        if (listener != null) handler.post(listener);
    }

    private void toastLater(String s) {
        handler.post(() -> android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_SHORT).show());
    }

    @Override
    public void onDestroy() {
        if (Build.VERSION.SDK_INT >= 26) stopForeground(STOP_FOREGROUND_REMOVE);
        else stopForeground(true);
        releasePlayer();
        if (session != null) {
            session.setActive(false);
            session.release();
            session = null;
        }
        I = null;
        notifyUi();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
