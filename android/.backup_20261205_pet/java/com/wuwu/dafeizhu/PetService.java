package com.wuwu.dafeizhu;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.BitmapDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.OvershootInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/**
 * 桌宠：一只趴在屏幕上的粉猪。
 *
 * 会呼吸、会溜达、会睡（整只上下起伏 + 冒一个 z），点一下有几种反应，
 * 但不管怎么动，猪的大小始终不变。拖到屏幕边会变成一枚竖长的猪头饼，
 * 点一下带弹性地拽回整只。
 */
public class PetService extends Service {
    public static final String TAG = "pet";
    static PetService I;

    static final int MIN_DP = 52, MAX_DP = 108, DEF_DP = 88;
    static final float DOCK_ALPHA = 0.84f;
    static final float DOCK_SY = 0.80f;       // 贴边时脑袋高度缩到 78%
    static final float DOCK_SX = 1.00f;       // 横向再压扁，变成贴边的窄条
    static final float DOCK_OVER = 0.66f;     // 一半宽度推到屏幕外，只露极窄一条

    private WindowManager wm;
    private FrameLayout root;
    private ImageView img;
    private TextView zz;
    private WindowManager.LayoutParams lp;
    private final Handler h = new Handler(Looper.getMainLooper());

    private BitmapDrawable bHug, bStand, bSleep, bWalk1, bWalk2, bWalkL, bWalkR, bHappy, bWink, bLove, bShy, bSurprise, bYawn, bWake, bPill;
    private float pillAspect = 0.62f;

    private int sizeDp = DEF_DP;
    private int sizePx;
    private int frameW, frameH;
    private int padX, padTop, padBot;
    private int screenW, screenH;
    private int x, y;
    private int downX, downY, startX, startY;
    private boolean dragging, hidden, justUndocked, docked, longFired;
    private Runnable longPressR;
    private long lastPillTap;
    private Runnable pillTapR;
    private String dockSide = "R";

    private int state = 0;   // 0 空闲 1 走路 2 睡 3 开心 4 眨眼 5 爱心 6 转圈 7 抖一抖 8 蹦跳 9 害羞 10 惊讶 11 睡醒
    private long stateUntil, stateFrom, idleSince, nextMove, lastTap, lastInteract;
    private int dir = 1, tickN;
    private boolean gaitQuad;                 // 当前这趟走路是四脚跑还是两脚摇
    private static final float SPIN_PIVOT_Y = 0.541f;   // 站立猪身高的中心（内容高 470/512）
    private float breath;
    private long nextZzz;
    private ValueAnimator anim;

    @Override
    public void onCreate() {
        super.onCreate();
        I = this;
        startForeground(771, buildNote());
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        screenW = getResources().getDisplayMetrics().widthPixels;
        screenH = getResources().getDisplayMetrics().heightPixels;

        bStand = load("pet/stand.png");
        bSleep = load("pet/sleep.png");
        bWalk1 = load("pet/walk1.png");
        bWalk2 = load("pet/walk2.png");
        bWalkL = load("pet/walkL.png");
        bWalkR = load("pet/walkR.png");
        bHappy = load("pet/happy.png");
        bWink = load("pet/wink.png");
        bLove = load("pet/love.png");
        bShy = load("pet/shy.png");
        bSurprise = load("pet/surprise.png");
        bYawn = load("pet/yawn.png");
        bWake = load("pet/wake.png");
        bPill = load("pet/pill.png");
        bHug = load("pet/hug.png");
        if (bPill != null && bPill.getIntrinsicHeight() > 0) {
            pillAspect = (float) bPill.getIntrinsicWidth() / bPill.getIntrinsicHeight();
        }

        android.content.SharedPreferences sp = getSharedPreferences("dfz", 0);
        sizeDp = Math.max(MIN_DP, Math.min(MAX_DP, sp.getInt("pet_size", DEF_DP)));
        sizePx = dp(sizeDp);
        dockSide = sp.getString("pet_dock", "R");
        docked = sp.getBoolean("pet_docked", false);
        measureFrame();

        x = sp.getInt("pet_x", screenW - frameW - dp(6));
        y = sp.getInt("pet_y", (int) (screenH * 0.62));
        clamp();

        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        img = new ImageView(this);
        img.setImageDrawable(bStand);
        img.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(sizePx, sizePx);
        ilp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        ilp.bottomMargin = padBot;
        root.addView(img, ilp);
        img.setPivotX(sizePx / 2f);
        img.setPivotY(sizePx);          // 支点在脚底：怎么起伏，最底下都不动

        zz = new TextView(this);
        zz.setText("z");
        zz.setTextColor(0xFFB8514D);
        zz.setTextSize(19);
        zz.setAlpha(0f);
        zz.setGravity(Gravity.CENTER);
        root.addView(zz, zzParams());

        lp = new WindowManager.LayoutParams(
                frameW, frameH,
                Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                        : WindowManager.LayoutParams.TYPE_PHONE,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = x;
        lp.y = y;
        applyDockLayout(false);

        root.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = (int) e.getRawX(); downY = (int) e.getRawY();
                        startX = lp.x; startY = lp.y; dragging = false;
                        justUndocked = false;
                        if (docked) justUndocked = true;   // 先只记下，等真的拖动再换回整只猪
                        longFired = false;
                        h.removeCallbacks(longPressR != null ? longPressR : () -> { });
                        if (!docked) {                     // 屏幕中间长按：小猪抱着小条
                            longPressR = () -> {
                                if (!dragging && !longFired) {
                                    longFired = true;
                                    dragging = false;
                                    openHoldBar();
                                }
                            };
                            h.postDelayed(longPressR, 420);
                        }
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        int dx = (int) e.getRawX() - downX, dy = (int) e.getRawY() - downY;
                        if (!dragging && (Math.abs(dx) > dp(6) || Math.abs(dy) > dp(6))) {
                            dragging = true;
                            if (longPressR != null) h.removeCallbacks(longPressR);
                            cancelAnim();
                            PetLauncher.dismiss();
                            if (justUndocked) {       // 从猪头饼开始拖：先变回整只猪
                                justUndocked = false;
                                docked = false;
                                img.setImageDrawable(bStand);
                                img.setPivotX(sizePx / 2f);
                                img.setPivotY(sizePx);
                                img.setAlpha(1f);
                                img.setRotation(0f);
                                img.setTranslationY(0f);
                            }
                            img.setAlpha(1f);
                            img.setScaleX(1f);
                            img.setScaleY(1f);
                        }
                        if (dragging) {
                            lp.x = startX + dx; lp.y = startY + dy;
                            clampLp();
                            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (longPressR != null) h.removeCallbacks(longPressR);
                        if (longFired) { longFired = false; return true; }
                        if (dragging) {
                            justUndocked = false;
                            lastInteract = System.currentTimeMillis();
                            x = lp.x; y = lp.y;
                            int bodyL = x + padX, bodyR = bodyL + sizePx;
                            boolean left = bodyL <= dp(1);                 // 猪身真的碰到左边
                            boolean right = bodyR >= screenW - dp(1);       // 猪身真的碰到右边
                            if (left || right) dock(left ? "L" : "R");
                            else savePos();
                        } else if (docked) {           // 贴边：单击弹应用条，双击打开大肥猪
                            justUndocked = false;
                            long nowT = System.currentTimeMillis();
                            if (nowT - lastPillTap < 460) {
                                lastPillTap = 0;
                                if (pillTapR != null) h.removeCallbacks(pillTapR);
                                openApp();
                            } else {
                                lastPillTap = nowT;
                                pillTapR = new Runnable() { public void run() { openAppBar(); } };
                                h.postDelayed(pillTapR, 300);
                            }
                        } else {
                            onTap();
                        }
                        return true;
                }
                return false;
            }
        });

        try { wm.addView(root, lp); } catch (Exception e) { stopSelf(); return; }
        idleSince = System.currentTimeMillis();
        lastInteract = idleSince;
        nextMove = idleSince + 7000;
        h.post(tick);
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

    private BitmapDrawable load(String path) {
        try {
            return new BitmapDrawable(getResources(), BitmapFactory.decodeStream(getAssets().open(path)));
        } catch (Exception e) {
            return null;
        }
    }

    private int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }
    private float dpf(float v) { return v * getResources().getDisplayMetrics().density; }

    private void clamp() {
        if (x < 0) x = 0;
        if (x > screenW - frameW) x = screenW - frameW;
        if (y < 0) y = 0;
        if (y > screenH - frameH) y = screenH - frameH;
    }

    private void clampLp() {
        // 允许猪身刚好贴到屏幕边（窗口本身可以多出去一个内边距）
        int minX = -padX, maxX = screenW - padX - sizePx;
        if (lp.x < minX) lp.x = minX;
        if (lp.x > maxX) lp.x = maxX;
        if (lp.y < 0) lp.y = 0;
        if (lp.y > screenH - frameH) lp.y = screenH - frameH;
    }

    private void savePos() {
        getSharedPreferences("dfz", 0).edit()
                .putInt("pet_x", lp.x).putInt("pet_y", lp.y)
                .putBoolean("pet_docked", docked).putString("pet_dock", dockSide).apply();
    }

    /* ── 贴边 / 拽出 ─────────────────────────────────────────── */

    private int dockedX(String side) {
        int visW = Math.round(sizePx * DOCK_SX * pillAspect);
        int over = Math.round(visW * DOCK_OVER);   // 再往外探一点，让脑袋像从屏幕边后面露出来
        return "L".equals(side) ? -Math.round((frameW - visW) / 2f) - over
                                : screenW - Math.round((frameW + visW) / 2f) + over;
    }

    /** 摆位置与形态：贴边时换成竖长椭圆的猪头，鼻子朝屏幕中间。 */
    private void applyDockLayout(boolean animate) {
        if (docked) {
            lp.x = dockedX(dockSide);
            if (lp.y < 0) lp.y = 0;
            if (lp.y > screenH - frameH) lp.y = screenH - frameH;
            img.setImageDrawable(bPill);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx / 2f);
            img.setScaleY(1f);
            img.setTranslationY(0f);
            img.setRotation(0f);
            if (!animate) {
                img.setScaleX("L".equals(dockSide) ? -DOCK_SX : DOCK_SX);
                img.setScaleY(DOCK_SY);
                img.setAlpha(DOCK_ALPHA);
            }
        } else {
            img.setImageDrawable(bStand);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx / 2f);
            img.setTranslationY(0f);
            img.setRotation(0f);
            if (!animate) {
                img.setScaleX(1f);
                img.setScaleY(1f);
                img.setAlpha(1f);
            }
        }
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
    }

    /** 贴边点一下：在猪头旁边弹出本机应用竖排，点哪个就在小窗里打开哪个。 */
    private void openAppBar() {
        int pillCenterY = lp.y + frameH - padBot - Math.round(sizePx * DOCK_SY / 2f);
        lastInteract = System.currentTimeMillis();
        img.setVisibility(View.INVISIBLE);           // 条开着的时候贴在边上的小猪彻底不显示
        PetLauncher.onDismiss = () -> h.postDelayed(() -> {
            if (!PetLauncher.showing() && img != null) img.setVisibility(View.VISIBLE);
        }, 200);
        PetLauncher.show(this, dockSide, pillCenterY);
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
        if (img == null) return;
        cancelAnim();
        state = 0;
        stateUntil = 0;
        stateFrom = System.currentTimeMillis();
        lastInteract = stateFrom;
        nextMove = stateFrom + 6000;
        img.setImageDrawable(bHug != null ? bHug : bHappy);
        img.setRotation(0f);
        img.setTranslationY(0f);
        img.setAlpha(1f);
        img.setScaleX(1f);
        img.setScaleY(1f);
        img.setPivotX(sizePx / 2f);
        img.setPivotY(sizePx);

        float d = getResources().getDisplayMetrics().density;
        int panelW = Math.round(42 * d);
        int pigCx = lp.x + frameW / 2;
        int topY = lp.y + padTop + Math.round(sizePx * 0.42f);   // 从胸口开始往下展开，不挡脸
        String side = pigCx > screenW / 2 ? "R" : "L";
        PetLauncher.onDismiss = () -> h.postDelayed(() -> {
            if (PetLauncher.showing() || img == null) return;
            img.setImageDrawable(bStand);
            state = 0;
            stateFrom = System.currentTimeMillis();
            lastInteract = stateFrom;
            nextMove = stateFrom + 6000;
        }, 200);
        PetLauncher.showBelow(this, pigCx - panelW / 2, topY, side, 2, true);
    }

    /** 贴边：换成猪头，淡入贴到边上。 */
    private void dock(String side) {
        dockSide = side;
        docked = true;
        state = 0;
        lp.x = dockedX(side);
        if (lp.y < 0) lp.y = 0;
        if (lp.y > screenH - frameH) lp.y = screenH - frameH;
        img.setImageDrawable(bPill);
        img.setPivotX(sizePx / 2f);
        img.setPivotY(sizePx / 2f);
        img.setScaleX("L".equals(side) ? -DOCK_SX : DOCK_SX);
        img.setScaleY(DOCK_SY * 0.94f);
        img.setAlpha(0.2f);
        img.setTranslationY(0f);
        img.setRotation(0f);
        cancelAnim();
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(230);
        anim.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            img.setAlpha(0.2f + (DOCK_ALPHA - 0.2f) * t);
            img.setScaleY(DOCK_SY * (0.94f + 0.06f * t));
        });
        anim.start();
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
        savePos();
    }

    /** 拽出：换回整只猪，弹一下站到屏内（只回弹，不变大变小）。 */
    private void undock(boolean animate) {
        docked = false;
        img.setImageDrawable(bStand);
        img.setPivotX(sizePx / 2f);
        img.setPivotY(sizePx / 2f);
        img.setRotation(0f);
        img.setTranslationY(0f);
        if ("L".equals(dockSide)) lp.x = dp(6);
        else lp.x = screenW - frameW - dp(6);
        if (lp.x < 0) lp.x = 0;
        if (lp.x > screenW - frameW) lp.x = screenW - frameW;
        if (lp.y < 0) lp.y = 0;
        if (lp.y > screenH - frameH) lp.y = screenH - frameH;

        if (!animate) {
            img.setScaleX(1f);
            img.setScaleY(1f);
            img.setAlpha(1f);
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            return;
        }
        cancelAnim();
        img.setScaleX(1f);
        img.setScaleY(1f);
        img.setAlpha(0.45f);
        anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(300);
        anim.setInterpolator(new OvershootInterpolator(2.0f));
        anim.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            img.setAlpha(0.45f + 0.55f * Math.min(1f, t * 1.8f));
            img.setTranslationY(-dp(6) * (1f - t));
        });
        anim.start();
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
        savePos();
        lastInteract = System.currentTimeMillis();
        idleSince = lastInteract;
    }

    private void cancelAnim() {
        try { if (anim != null) anim.cancel(); } catch (Exception ignored) { }
        anim = null;
    }

    /* ── 点击反应 ───────────────────────────────────────────── */

    private void onTap() {
        long now = System.currentTimeMillis();
        if (now - lastTap < 320) {
            lastTap = 0;
            try {
                Intent it = new Intent(this, RoomWebActivity.class);
                it.putExtra("room", "home");
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(it);
            } catch (Exception ignored) { }
            return;
        }
        lastTap = now;
        idleSince = now;
        lastInteract = now;
        stateFrom = now;
        zz.setAlpha(0f);

        if (state == 2) {                    // 睡着被点：先爬起来、擦眼睛、再站起来
            state = 11;
            stateUntil = now + 3100;
            return;
        }

        double r = Math.random();
        if (r < 0.18) { state = 3; stateUntil = now + 1000; }
        else if (r < 0.30) { state = 4; stateUntil = now + 900; }
        else if (r < 0.42) { state = 5; stateUntil = now + 1000; }
        else if (r < 0.53) { state = 6; stateUntil = now + 900; }
        else if (r < 0.63) { state = 7; stateUntil = now + 760; }
        else if (r < 0.76) { state = 8; stateUntil = now + 1100; }
        else if (r < 0.88) { state = 9; stateUntil = now + 1200; }
        else { state = 10; stateUntil = now + 900; }
    }

    /* ── 每帧 ───────────────────────────────────────────────── */

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            try { step(); } catch (Throwable ignored) { }
            h.postDelayed(this, 110);
        }
    };

    private float prog(long now, long dur) {
        float p = (now - stateFrom) / (float) dur;
        if (p < 0) p = 0;
        if (p > 1) p = 1;
        return p;
    }

    private void step() {
        if (img == null) return;
        // 兜底：窗口被系统收掉（息屏、清内存）就自己挂回去，不然小猪会"消失"
        if (root != null && !root.isAttachedToWindow()) {
            try { wm.addView(root, lp); } catch (Throwable ignored) { }
        }
        if (PetLauncher.showing()) {
            if (!PetLauncher.attached()) PetLauncher.dismiss();   // 条其实已经没了
            else return;                                          // 条开着时小猪保持不动
        }
        // ★ 被要求隐藏时（看片、开抽屉）就别再自愈成 VISIBLE：
        //   这一步以前无条件把猪设回可见，导致「原生播放器里猪会自己冒出来挡画面」。
        if (hidden) {
            try {
                if (root != null && root.getVisibility() != View.GONE) root.setVisibility(View.GONE);
            } catch (Throwable ignored) { }
            if (img.getVisibility() != View.GONE) img.setVisibility(View.GONE);
            return;
        }
        if (img.getVisibility() != View.VISIBLE) img.setVisibility(View.VISIBLE);
        long now = System.currentTimeMillis();
        tickN++;
        breath += 0.16f;

        if (docked) {                        // 贴边：猪头贴着边轻轻呼吸
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            float bd = (float) Math.sin(breath * 0.5);
            float bs = DOCK_SY * (1f + 0.03f * bd);
            float bw = DOCK_SX * (1f - 0.02f * bd);
            img.setScaleY(bs);
            img.setScaleX("L".equals(dockSide) ? -bw : bw);
            return;
        }

        // 太久没人理就睡，站着溜达着都算
        if (!dragging && (state == 0 || state == 1) && now - lastInteract > 40000) {
            state = 2;
            stateFrom = now;
            lastInteract = now;
            nextZzz = now + 400;
        }

        if (state == 6) {                    // 转圈：绕身体中心转，整只猪都在框内
            img.setImageDrawable(bStand);
            // 转起来要占对角线：按窗宽算一个刚好装得下的缩放，防止被窗口边切掉
            float need = 1.282f * sizePx;            // 猪身对角线
            float fitX = (frameW - dpf(4)) / need;
            float fitY = 2f * (padBot + 0.459f * sizePx - dpf(4)) / need;
            float sp = Math.min(0.98f, Math.min(fitX, fitY));
            img.setScaleX(sp); img.setScaleY(sp);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx * SPIN_PIVOT_Y);   // 身体中心，转起来不会被框切掉
            img.setRotation(prog(now, 900) * 360f);
            if (now > stateUntil) {
                img.setRotation(0f); img.setScaleX(1f); img.setScaleY(1f);
                img.setPivotY(sizePx);
                state = 0; idleSince = now;
            }
            return;
        }

        if (state == 7) {                    // 抖一抖（绕脚底扭，不挪位置）
            img.setImageDrawable(bHappy);
            img.setScaleX(1f); img.setScaleY(1f);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            img.setRotation((float) Math.sin(breath * 3.4) * 11f);
            if (now > stateUntil) { img.setRotation(0f); state = 0; idleSince = now; }
            return;
        }

        img.setRotation(0f);

        if (state == 8) {                    // 蹦跳：原地蹦两下，落回原地
            img.setImageDrawable(bHappy);
            float p8 = prog(now, 1100);
            float hop = (float) Math.abs(Math.sin(p8 * Math.PI * 2));
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            img.setTranslationY(-dpf(20) * hop);
            img.setScaleY(1f - 0.05f * hop);
            img.setScaleX(1f + 0.04f * hop);
            if (now > stateUntil) {
                img.setTranslationY(0f); img.setScaleX(1f); img.setScaleY(1f);
                state = 0; idleSince = now;
            }
            return;
        }

        if (state == 9) {                    // 害羞：双手捧脸，脚底不动左右扭两下
            img.setImageDrawable(bShy);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            img.setScaleX(1f);
            img.setScaleY(1f);
            float p9 = prog(now, 1200);
            img.setRotation((float) Math.sin(p9 * Math.PI * 4) * 5f);
            if (now > stateUntil) {
                img.setRotation(0f);
                state = 0; idleSince = now;
            }
            return;
        }

        if (state == 10) {                   // 吓一跳：脚底钉住，先拉长再回弹
            img.setImageDrawable(bSurprise);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            float p10 = prog(now, 900);
            float k = (float) Math.sin(p10 * Math.PI);
            img.setScaleY(1f + 0.10f * k);
            img.setScaleX(1f - 0.06f * k);
            if (now > stateUntil) {
                img.setScaleX(1f); img.setScaleY(1f);
                state = 0; idleSince = now;
            }
            return;
        }

        if (state == 5) {                    // 爱心眼：脚底不动，轻轻抻两下
            img.setImageDrawable(bLove);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            float s = (float) Math.abs(Math.sin(prog(now, 1000) * Math.PI * 2));
            img.setScaleY(1f + 0.05f * s);
            img.setScaleX(1f - 0.03f * s);
            if (now > stateUntil) { img.setScaleY(1f); img.setScaleX(1f); state = 0; idleSince = now; }
            return;
        }

        if (state == 4) {                    // 眨眼
            img.setImageDrawable(bWink);
            img.setScaleX(1f); img.setScaleY(1f);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            if (now > stateUntil) { state = 0; idleSince = now; }
            return;
        }

        if (state == 3) {                    // 开心：脚底不动，往上抻两下
            img.setImageDrawable(bHappy);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            float s = (float) Math.abs(Math.sin(prog(now, 1000) * Math.PI * 2));
            img.setScaleY(1f + 0.11f * s);
            img.setScaleX(1f - 0.07f * s);
            if (now > stateUntil) { img.setScaleY(1f); img.setScaleX(1f); state = 0; idleSince = now; }
            return;
        }

        if (state == 11) {                   // 睡醒：躺着抖一下 → 坐起打哈欠 → 揉眼睛 → 高兴站起
            long e = now - stateFrom;
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            img.setTranslationY(0f);
            if (e < 500) {                   // 翻个身睁眼
                img.setImageDrawable(bSleep);
                img.setScaleX(1f);
                img.setScaleY(1f + 0.03f * (float) Math.sin(e / 500f * Math.PI));
                img.setRotation((float) Math.sin(e / 120f) * 3f);
            } else if (e < 1300) {           // 坐起来打个哈欠
                img.setImageDrawable(bYawn);
                img.setRotation(0f);
                img.setScaleX(1f);
                img.setScaleY(1f);
            } else if (e < 2100) {           // 抬起蹄子擦眼睛
                img.setImageDrawable(bWake);
                img.setScaleX(1f);
                img.setScaleY(1f);
                img.setRotation((float) Math.sin((e - 1300) / 800f * Math.PI * 3) * 6f);
            } else if (e < 3100) {           // 高兴站起来
                img.setImageDrawable(bHappy);
                img.setRotation(0f);
                float k = (float) Math.abs(Math.sin((e - 2100) / 1000f * Math.PI * 2));
                img.setScaleY(1f + 0.09f * k);
                img.setScaleX(1f - 0.06f * k);
            } else {
                img.setImageDrawable(bStand);
                img.setRotation(0f);
                img.setScaleX(1f);
                img.setScaleY(1f);
                state = 0;
                idleSince = now;
                nextMove = now + 2500;
            }
            return;
        }

        if (state == 2) {                    // 睡：脚底钉住，身体一呼一吸地变形
            img.setImageDrawable(bSleep);
            img.setTranslationY(0f);
            img.setPivotX(sizePx / 2f);
            img.setPivotY(sizePx);
            float b = (float) Math.sin(breath * 0.9);   // 呼吸节拍
            img.setScaleY(1f + 0.075f * b);             // 起来变高
            img.setScaleX(1f - 0.055f * b);             // 起来变窄；沉下去则变矮变宽
            if (now > nextZzz) { nextZzz = now + 1600; spawnZ(); }
            return;
        }

        if (state == 1) {                    // 走路：四脚小跑 / 两脚摇摆，随机挑一种
            img.setTranslationY(0f);
            if (gaitQuad) {                  // 四只脚：侧身小跑，两帧换腿
                img.setImageDrawable(((tickN / 2) % 2 == 0) ? bWalk1 : bWalk2);
                img.setPivotX(sizePx / 2f);
                img.setPivotY(sizePx);
                img.setRotation(0f);
                float st = (float) Math.abs(Math.sin(tickN * 0.62f));
                img.setScaleY(1f + 0.045f * st);
                float sw = 1f - 0.03f * st;
                img.setScaleX(dir >= 0 ? sw : -sw);
            } else {                         // 两只脚：左右脚交替离地迈步
                boolean leftStep = (tickN / 3) % 2 == 0;
                img.setImageDrawable(leftStep ? bWalkL : bWalkR);
                img.setRotation(0f);
                img.setPivotX(sizePx / 2f);
                img.setPivotY(sizePx);
                img.setScaleY(1f);
                img.setScaleX(dir >= 0 ? 1f : -1f);
            }
            lp.x += dir * dp(2);
            if (lp.x < 0) { lp.x = 0; dir = 1; }
            if (lp.x > screenW - frameW) { lp.x = screenW - frameW; dir = -1; }
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) { }
            if (now > stateUntil) {
                state = 0; idleSince = now;
                img.setRotation(0f);
                img.setPivotX(sizePx / 2f);
                img.setPivotY(sizePx);
                img.setScaleX(1f);
                img.setScaleY(1f);
                nextMove = now + 6000 + (long) (Math.random() * 9000);
                img.setTranslationY(0f);
                savePos();
            }
            return;
        }

        // 空闲：站着轻轻呼吸，脚底不动
        img.setImageDrawable(bStand);
        img.setTranslationY(0f);
        img.setPivotX(sizePx / 2f);
        img.setPivotY(sizePx);
        float bi = (float) Math.sin(breath * 0.55);
        img.setScaleY(1f + 0.022f * bi);
        img.setScaleX(1f - 0.016f * bi);

        if (now > nextMove) {
            double r = Math.random();
            if (r < 0.55) {
                dir = Math.random() < 0.5 ? -1 : 1;
                gaitQuad = Math.random() < 0.5;      // 随机：四只脚跑 / 两只脚摇
                state = 1;
                stateFrom = now;
                stateUntil = now + 1200 + (long) (Math.random() * 2600);
            } else if (r < 0.68) {
                state = 3; stateFrom = now; stateUntil = now + 1000;
            } else if (r < 0.78) {
                state = 4; stateFrom = now; stateUntil = now + 800;
            } else {
                nextMove = now + 9000 + (long) (Math.random() * 12000);
            }
        }
    }

    /** 冒一个小 z：往上飘、放大、淡出。整个帧顶部留了空位，飘到猪头上方。 */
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
        FrameLayout.LayoutParams ilp = (FrameLayout.LayoutParams) img.getLayoutParams();
        ilp.width = sizePx;
        ilp.height = sizePx;
        ilp.bottomMargin = padBot;
        img.setLayoutParams(ilp);
        zz.setLayoutParams(zzParams());
        clampLp();
        applyDockLayout(false);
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
        PendingIntent pi = PendingIntent.getActivity(this, 1, open, PendingIntent.FLAG_UPDATE_CURRENT);

        Intent off = new Intent(this, PetService.class).putExtra("stop", true);
        PendingIntent po = PendingIntent.getService(this, 2, off, PendingIntent.FLAG_UPDATE_CURRENT);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26 ? new Notification.Builder(this, ch) : new Notification.Builder(this);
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
            h.post(() -> { if (root != null) applySize(s); });
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        PetLauncher.dismiss();
        h.removeCallbacksAndMessages(null);
        try { if (anim != null) anim.cancel(); } catch (Exception ignored) { }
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
        if (s == null) return;
        s.h.post(() -> {
            long now = System.currentTimeMillis();
            s.docked = false;
            s.gaitQuad = quad;
            s.state = st;
            s.stateFrom = now;
            s.stateUntil = now + 4000;
            s.anim = null;
            s.img.setRotation(0f);
            s.img.setAlpha(1f);
            s.img.setScaleX(1f);
            s.img.setScaleY(1f);
            s.img.setPivotX(s.sizePx / 2f);
            s.img.setPivotY(s.sizePx);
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
