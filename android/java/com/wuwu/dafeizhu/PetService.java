package com.wuwu.dafeizhu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentCallbacks;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 桌宠：一只趴在屏幕上的粉猪。
 *
 * 会呼吸、会溜达、会睡、点一下有反应，拖到屏幕边会变成一枚竖长的猪头饼。
 * 动作连贯性交给 PetEngine：姿态层叠 + 形变弹簧 + 动作链，
 * 换姿态是交叉淡入而不是硬切，睡醒是一条七段的链，拖起来会有被提住的钟摆。
 */
public class PetService extends Service {
    public static final String TAG = "pet";
    static PetService I;

    static final int MIN_DP = 52, MAX_DP = 108, DEF_DP = 88;

    private WindowManager wm;
    private FrameLayout root;
    private PetView petView;
    private TextView zz;
    private WindowManager.LayoutParams lp;
    private final Handler h = new Handler(Looper.getMainLooper());

    private PetEngine engine;
    private float pillAspect = 505f / 760f;

    private int sizeDp = DEF_DP;
    private int sizePx;
    private int frameW, frameH;
    private int padX, padTop, padBot;
    private int screenW, screenH;

    private boolean hidden, longFired;
    private int invisibleTicks, triedType;
    private android.os.PowerManager pm;
    private Runnable longPressR;
    private long lastPillTap;
    private Runnable pillTapR;

    private long lastNs, lastTouchNs, lastMoveNs;

    private static final String[] POSE_NAMES = {
            "stand", "sleep", "walk1", "walk2", "walkL", "walkR", "happy", "wink", "love", "shy",
            "surprise", "yawn", "wake", "hug", "pill",
            "lift", "lift2", "droop", "rise", "stretch", "blink"
    };

    @Override
    public void onCreate() {
        super.onCreate();
        I = this;
        startForeground(771, buildNote());

        // 换方向（进横屏游戏之类）时，把猪挪到当前方向的侧边上，别再停在横竖屏共用的旧坐标里
        registerComponentCallbacks(new ComponentCallbacks() {
            @Override public void onConfigurationChanged(Configuration c) {
                h.post(() -> applyStage());
            }
            @Override public void onLowMemory() { }
        });
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;

        android.content.SharedPreferences sp = getSharedPreferences("dfz", 0);
        sizeDp = Math.max(MIN_DP, Math.min(MAX_DP, sp.getInt("pet_size", DEF_DP)));
        sizePx = dp(sizeDp);
        measureFrame();

        int sx0 = sp.getInt("pet_x", screenW - frameW - dp(6));
        int sy0 = sp.getInt("pet_y", (int) (screenH * 0.62));
        boolean docked = sp.getBoolean("pet_docked", false);
        String dockSide = sp.getString("pet_dock", "R");

        engine = new PetEngine(sizePx, screenW, screenH, padX, padTop, padBot,
                dpf(18), dpf(12));
        // 存档可能是上一个方向存的（横屏坐标拿到竖屏用就会跑到屏幕外），先拉回屏幕内
        float sxSafe = Math.max(2, Math.min(sx0, screenW - engine.frameW() - 2));
        float sySafe = Math.max(0, Math.min(sy0, screenH - engine.frameH()));
        engine.setFrame(sxSafe, sySafe);

        petView = new PetView(this, engine);
        loadPoses();

        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.addView(petView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        zz = new TextView(this);
        zz.setText("z");
        zz.setTextColor(0xFFB8514D);
        zz.setTextSize(19);
        zz.setAlpha(0f);
        zz.setGravity(Gravity.CENTER);
        root.addView(zz, zzParams());

        lp = new WindowManager.LayoutParams(
                frameW, frameH,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        // 横屏全屏游戏里刘海屏两侧是挖孔区，不允许伸进去的话猪会被挤到黑边后面
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }

        if (docked) {
            engine.dockSide = dockSide;
            engine.dock(dockSide);
            // 恢复存档里的高度，别强制跳到屏幕下方
            engine.setFrame(engine.dockedX(dockSide), sySafe);
        } else {
            engine.setFrame(clampX(sx0), clampY(sy0));
        }
        lp.x = Math.round(engine.frame[0]);
        lp.y = Math.round(engine.frame[1]);

        engine.onZzz = this::spawnZ;
        engine.onWake = () -> { try { zz.setAlpha(0f); } catch (Exception ignored) { } };

        root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: {
                        longFired = false;
                        lastTouchNs = System.nanoTime();
                        engine.pointerDown(e.getRawX(), e.getRawY());
                        if (!engine.docked) {
                            if (longPressR != null) h.removeCallbacks(longPressR);
                            longPressR = () -> {
                                if (!engine.dragging && !longFired) {
                                    longFired = true;
                                    openHoldBar();
                                }
                            };
                            h.postDelayed(longPressR, 420);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE: {
                        long ns = System.nanoTime();
                        float dt = Math.min(0.05f, (ns - lastTouchNs) / 1e9f);
                        lastTouchNs = ns;
                        engine.pointerMove(e.getRawX(), e.getRawY(), dt);
                        lastMoveNs = ns;
                        if (engine.dragging) {
                            if (longPressR != null) h.removeCallbacks(longPressR);
                            PetLauncher.dismiss();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL: {
                        if (longPressR != null) h.removeCallbacks(longPressR);
                        if (longFired) { longFired = false; return true; }
                        boolean wasDrag = engine.dragging;
                        boolean wasDock = engine.docked;
                        if (wasDrag) {
                            engine.pointerUp();
                            savePos();
                        } else if (wasDock) {
                            engine.pointerCancel();
                            long nowT = System.currentTimeMillis();
                            if (nowT - lastPillTap < 460) {
                                lastPillTap = 0;
                                if (pillTapR != null) h.removeCallbacks(pillTapR);
                                openApp();
                            } else {
                                lastPillTap = nowT;
                                pillTapR = () -> openAppBar();
                                h.postDelayed(pillTapR, 300);
                            }
                        } else {
                            engine.pointerUp();
                            engine.setAutoWake();
                        }
                        return true;
                    }
                }
                return false;
            }
        });

        try { addRoot(); } catch (Exception e) { stopSelf(); return; }
        h.post(tick);
    }

    /* ── 悬浮窗口：类型与重挂 ───────────────────────────────── */

    static int fallbackType() {
        return Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;
    }

    /** 无障碍服务开着时优先用无障碍悬浮窗：游戏加速/防误触不会拦它，也不需要悬浮窗权限。 */
    static int overlayType() {
        if (DfzAccessibility.ready()) return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        return fallbackType();
    }

    /** 挂窗口：首选类型失败（比如无障碍刚被关掉）就退回普通悬浮窗。 */
    private void addRoot() {
        lp.type = overlayType();
        triedType = lp.type;
        try {
            wm.addView(root, lp);
        } catch (Throwable t) {
            lp.type = fallbackType();
            wm.addView(root, lp);
        }
    }

    private void rebuildWindow() {
        try { if (root.getParent() != null) wm.removeViewImmediate(root); } catch (Throwable ignored) { }
        lp.width = frameW; lp.height = frameH;
        lp.x = Math.round(engine.frame[0]); lp.y = Math.round(engine.frame[1]);
        try { addRoot(); } catch (Throwable ignored) { }
    }

    private void loadPoses() {
        for (String n : POSE_NAMES) {
            try {
                Bitmap b = BitmapFactory.decodeStream(getAssets().open("pet/" + n + ".png"));
                if (b == null) continue;
                petView.put(n, b);
                if ("pill".equals(n)) {
                    pillAspect = b.getWidth() / (float) b.getHeight();
                    engine.pillAspect = pillAspect;
                }
            } catch (Exception ignored) { }
        }
    }

    private FrameLayout.LayoutParams zzParams() {
        FrameLayout.LayoutParams zlp = new FrameLayout.LayoutParams(dp(38), dp(38));
        zlp.gravity = Gravity.TOP | Gravity.START;
        zlp.leftMargin = frameW / 2 + (int) (sizePx * 0.20);
        zlp.topMargin = padTop - dp(12);
        return zlp;
    }

    private void measureFrame() {
        padX = dp(12);
        padTop = dp(46);
        padBot = dp(16);
        frameW = sizePx + padX * 2;
        frameH = sizePx + padTop + padBot;
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private float dpf(float v) { return v * getResources().getDisplayMetrics().density; }

    private int clampX(int v) { return Math.max(0, Math.min(screenW - frameW, v)); }
    private int clampY(int v) { return Math.max(0, Math.min(screenH - frameH, v)); }

    private void savePos() {
        getSharedPreferences("dfz", 0).edit()
                .putInt("pet_x", Math.round(engine.frame[0]))
                .putInt("pet_y", Math.round(engine.frame[1]))
                .putBoolean("pet_docked", engine.docked)
                .putString("pet_dock", engine.dockSide).apply();
    }

    /* ── 窗口跟随引擎 ───────────────────────────────────────── */

    private void applyStage() {
        if (engine == null || root == null) return;
        if (engine.dragging) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean rotated = dm.widthPixels != engine.stageW || dm.heightPixels != engine.stageH;
        screenW = dm.widthPixels;
        screenH = dm.heightPixels;
        engine.setStage(dm.widthPixels, dm.heightPixels);
        syncWindow();
        if (petView != null) petView.invalidate();
        savePos();
        // 转屏后 Surface 尺寸不会自己跟着换，重建一次窗口才画得出来
        if (rotated && lp != null) rebuildWindow();
    }

    private void syncWindow() {
        if (lp == null || root == null) return;
        int nx = Math.round(engine.frame[0]), ny = Math.round(engine.frame[1]);
        if (nx != lp.x || ny != lp.y) {
            lp.x = nx; lp.y = ny;
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
        }
    }

    /* ── 贴边点一下：弹出应用条 ─────────────────────────────── */

    private void openAppBar() {
        if (petView == null) return;
        int pillCenterY = lp.y + frameH - padBot - Math.round(sizePx * PetEngine.DOCK_SY / 2f);
        engine.interact();
        petView.setVisibility(View.INVISIBLE);
        PetLauncher.onDismiss = () -> h.postDelayed(() -> {
            if (!PetLauncher.showing() && petView != null) petView.setVisibility(View.VISIBLE);
        }, 200);
        PetLauncher.show(this, engine.dockSide, pillCenterY);
    }

    /** 双击贴边的小猪：打开大肥猪本体 */
    private void openApp() {
        try {
            Intent it = new Intent(this, RoomWebActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.putExtra("room", "home");
            startActivity(it);
        } catch (Throwable ignored) { }
    }

    /** 屏幕中间长按：小猪抱着小条给你看 */
    private void openHoldBar() {
        if (petView == null || engine == null) return;
        engine.stopSeq();
        engine.state = "hold";
        engine.setBase(PetEngine.Base.id());
        engine.setCh(new PetEngine.Ch().bob(0).sway(0).shake(0).pulse(0).hop(0).nod(0).breath(0.4f));
        engine.setPose("hug", 160);
        engine.setAutoWake();

        float d = getResources().getDisplayMetrics().density;
        int panelW = Math.round(42 * d);
        int pigCx = lp.x + frameW / 2;
        int topY = lp.y + padTop + Math.round(sizePx * 0.42f);
        String side = pigCx > screenW / 2 ? "R" : "L";
        PetLauncher.onDismiss = () -> h.postDelayed(() -> {
            if (PetLauncher.showing() || petView == null) return;
            engine.state = "idle";
            engine.setPose("stand", 240);
            engine.setCh(new PetEngine.Ch().breath(PetEngine.IDLE_BREATH));
            engine.setAutoWake();
        }, 200);
        PetLauncher.showBelow(this, pigCx - panelW / 2, topY, side, 2, true);
    }

    /* ── 每帧 ───────────────────────────────────────────────── */

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            long ns = System.nanoTime();
            float dt = lastNs == 0 ? 0.016f : Math.min(0.06f, (ns - lastNs) / 1e9f);
            lastNs = ns;
            try {
                // 兜底：窗口被系统收掉（息屏、进游戏、清内存）就自己挂回去
                if (root != null && !root.isAttachedToWindow()) {
                    try { if (root.getParent() != null) wm.removeViewImmediate(root); } catch (Throwable ignored) { }
                    try { addRoot(); } catch (Throwable ignored) { }
                    invisibleTicks = 0;
                } else if (root != null && !hidden && root.getVisibility() == View.VISIBLE) {
                    // 窗口还挂着却被系统藏起来（游戏加速拦悬浮窗）：亮屏时连续 1.5 秒看不见就重建
                    boolean screenOn = pm == null || pm.isInteractive();
                    if (screenOn && root.getWindowVisibility() != View.VISIBLE) {
                        if (++invisibleTicks >= 90) { invisibleTicks = 0; rebuildWindow(); }
                    } else invisibleTicks = 0;
                    // 无障碍服务后来开了/关了：换更稳的窗口类型
                    if (overlayType() != triedType) rebuildWindow();
                }
                // 屏幕尺寸对不上（转横屏、游戏改分辨率、分屏）就立刻换画布重贴边，不等系统回调
                android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
                if (dm.widthPixels != engine.stageW || dm.heightPixels != engine.stageH) applyStage();
                if (PetLauncher.showing() && !PetLauncher.attached()) PetLauncher.dismiss();

                // 松手兜底：手指移出窗口时 UP 可能被系统吞掉，别让猪一直挂在「被提起」
                if (engine.dragging && lastMoveNs > 0
                        && (System.nanoTime() - lastMoveNs) > 300_000_000L) {
                    engine.pointerUp();
                    savePos();
                    lastMoveNs = 0;
                }
                if (!hidden && root != null && root.getVisibility() == View.VISIBLE
                        && !PetLauncher.showing()) {
                    engine.update(dt);
                    petView.invalidate();
                    syncWindow();
                }
            } catch (Throwable ignored) { }
            h.postDelayed(this, 16);
        }
    };

    /** 冒一个小 z：往上飘、放大、淡出。 */
    private void spawnZ() {
        try {
            zz.animate().cancel();
            zz.setAlpha(0.95f);
            zz.setTranslationY(0f);
            zz.setTranslationX(0f);
            zz.setScaleX(0.7f);
            zz.setScaleY(0.7f);
            zz.animate()
                    .translationY(-dp(24))
                    .translationX(dp(10))
                    .scaleX(1.55f).scaleY(1.55f)
                    .alpha(0f)
                    .setDuration(1800)
                    .start();
        } catch (Exception ignored) { }
    }

    /* ── 尺寸 ───────────────────────────────────────────────── */

    private void applySize(int dpVal) {
        sizeDp = Math.max(MIN_DP, Math.min(MAX_DP, dpVal));
        sizePx = dp(sizeDp);
        measureFrame();
        lp.width = frameW;
        lp.height = frameH;
        zz.setLayoutParams(zzParams());
        engine.setSize(sizePx);
        syncWindow();
        savePos();
        getSharedPreferences("dfz", 0).edit().putInt("pet_size", sizeDp).apply();
    }

    /* ── 通知 ───────────────────────────────────────────────── */

    private Notification buildNote() {
        String ch = "pet";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel c = new NotificationChannel(ch, "桌宠", NotificationManager.IMPORTANCE_LOW);
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        Intent open = new Intent(this, RoomWebActivity.class);
        open.putExtra("room", "home");
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, piFlags);

        Intent off = new Intent(this, PetService.class).putExtra("stop", true);
        PendingIntent po = PendingIntent.getService(this, 2, off, piFlags);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, ch) : new Notification.Builder(this);
        b.setContentTitle("桌宠在陪你")
                .setContentText("点它有反应，拖着走，拖到边上会变成一枚猪头饼")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setContentIntent(pi)
                .setOngoing(true)
                .setColor(Color.parseColor("#D9552B"))
                .addAction(new Notification.Action.Builder(null, "收起来", po).build());
        return b.build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && intent.getBooleanExtra("stop", false)) {
            getSharedPreferences("dfz", 0).edit().putBoolean("pet_on", false).apply();
            stopSelf();
            return START_NOT_STICKY;
        }
        if (intent != null && intent.hasExtra("size")) {
            final int s = intent.getIntExtra("size", sizeDp);
            h.post(() -> { if (root != null && engine != null) applySize(s); });
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        PetLauncher.dismiss();
        h.removeCallbacksAndMessages(null);
        if (root != null && wm != null) {
            try { wm.removeView(root); } catch (Exception ignored) { }
        }
        root = null;
        I = null;
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    static boolean running() { return I != null; }

    /** 调试用：强制进入某个状态（0 空闲 1 走路 2 睡 3 开心 6 转圈） */
    static void force(int st, boolean quad) {
        PetService s = I;
        if (s == null || s.engine == null) return;
        s.h.post(() -> {
            PetEngine e = s.engine;
            e.docked = false;
            e.dragging = false;
            e.state = "idle";
            e.setBase(PetEngine.Base.id());
            switch (st) {
                case 1: e.walk(0, quad ? "quad" : "two", 4f); break;
                case 2: e.sleep(); break;
                case 3: e.react("happy"); break;
                case 6: e.react("spin"); break;
                default: e.stopSeq(); e.setPose("stand", 0); break;
            }
        });
    }

    static int currentSize() {
        PetService s = I;
        if (s != null) return s.sizeDp;
        return 0;
    }

    static void setSize(android.content.Context ctx, int dpVal) {
        int v = Math.max(MIN_DP, Math.min(MAX_DP, dpVal));
        ctx.getSharedPreferences("dfz", 0).edit().putInt("pet_size", v).apply();
        PetService s = I;
        if (s != null && s.root != null) s.h.post(() -> { try { s.applySize(v); } catch (Exception ignored) { } });
    }

    static void setHidden(boolean hide) {
        final PetService s = I;
        if (s == null || s.root == null) return;
        s.h.post(() -> {
            try {
                s.hidden = hide;
                s.root.setVisibility(hide ? View.GONE : View.VISIBLE);
            } catch (Exception ignore) { }
        });
    }
}
