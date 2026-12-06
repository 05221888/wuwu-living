package com.wuwu.dafeizhu;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * DSH 灵动岛：
 * 干活时是一枚小胶囊（呼吸点 + 任务名 + 计时），干完自动展开成结果卡，
 * 9 秒后收起。系统悬浮窗，App 退到后台也挂在屏幕顶部。
 */
final class DshIsland extends FrameLayout {

    private static final int W_PILL = 216;
    private static final int H_PILL = 40;
    private static final int W_CARD = 306;
    private static final int H_CARD = 112;
    private static final int DONE_GREEN = 0xFF6FBF9A;

    private final WindowManager wm;
    final WindowManager.LayoutParams lp;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final LinearLayout row, card;
    private final android.widget.ImageView pig;
    private final TextView rowTitle, rowSub, rowTime;
    private final TextView cardHead, cardTitle, cardSub, cardHint;

    private boolean expanded;
    private boolean visible;
    private long touchAt;
    private long lastDoneAt = -1;

    DshIsland(Context c, WindowManager wm, WindowManager.LayoutParams lp) {
        super(c);
        this.wm = wm;
        this.lp = lp;
        setVisibility(GONE);
        setBackground(round(0xF20E0F12, 0x1FFFFFFF, H_PILL / 2f));

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(13), 0, dp(11), 0);
        addView(row, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        pig = new android.widget.ImageView(c);
        // 用品牌那只猪（位图），手绘矢量那版笔画太糙，缩到 18dp 更像一团墨
        int rid = c.getResources().getIdentifier("ic_island_pig", "drawable", c.getPackageName());
        if (rid == 0) rid = c.getResources().getIdentifier("ic_stat_pig", "drawable", c.getPackageName());
        if (rid != 0) pig.setImageResource(rid); else pig.setVisibility(GONE);
        pig.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        row.addView(pig, new LinearLayout.LayoutParams(dp(19), dp(19)));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        clp.leftMargin = dp(10);
        row.addView(col, clp);

        rowTitle = new TextView(c);
        rowTitle.setTextColor(0xFFF3EDE3);
        rowTitle.setTextSize(12.5f);
        rowTitle.setTypeface(Typeface.DEFAULT_BOLD);
        rowTitle.setSingleLine(true);
        col.addView(rowTitle);

        rowSub = new TextView(c);
        rowSub.setTextColor(Ui.MUTED);
        rowSub.setTextSize(10f);
        rowSub.setSingleLine(true);
        rowSub.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(1);
        col.addView(rowSub, slp);

        rowTime = new TextView(c);
        rowTime.setTextColor(Ui.BRASS);
        rowTime.setTextSize(10.5f);
        rowTime.setGravity(Gravity.CENTER);
        rowTime.setPadding(dp(8), 0, dp(2), 0);
        row.addView(rowTime);

        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(11));
        card.setVisibility(GONE);
        addView(card, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout head = new LinearLayout(c);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(head, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        cardHead = new TextView(c);
        cardHead.setText("✓ 干完了");
        cardHead.setTextColor(DONE_GREEN);
        cardHead.setTextSize(13f);
        cardHead.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(cardHead, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        cardHint = new TextView(c);
        cardHint.setText("点开看结果");
        cardHint.setTextColor(Ui.MUTED);
        cardHint.setTextSize(10f);
        head.addView(cardHint);

        cardTitle = new TextView(c);
        cardTitle.setTextColor(0xFFF3EDE3);
        cardTitle.setTextSize(14.5f);
        cardTitle.setTypeface(Typeface.DEFAULT_BOLD);
        cardTitle.setSingleLine(true);
        cardTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(7);
        card.addView(cardTitle, tlp);

        cardSub = new TextView(c);
        cardSub.setTextColor(Ui.MUTED);
        cardSub.setTextSize(10.5f);
        cardSub.setSingleLine(true);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(3);
        card.addView(cardSub, blp);

        setOnClickListener(v -> openDsh());
    }

    private void openDsh() {
        try {
            Intent i = new Intent(getContext(), RoomWebActivity.class);
            i.putExtra("room", "dsh");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            getContext().startActivity(i);
        } catch (Throwable ignored) {}
        touchAt = System.currentTimeMillis();
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    private GradientDrawable round(int fill, int stroke, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    boolean isShownNow() { return visible; }

    /** 服务每 500ms 调一次。 */
    void syncNow() {
        if (!DshWork.islandEnabled(getContext()) || !DshWork.showing()) {
            if (visible) hideSelf();
            return;
        }
        boolean done = !DshWork.isWorking();
        if (!visible) showSelf();

        if (done) {
            long at = DshWork.doneAt();
            if (at != lastDoneAt) {
                lastDoneAt = at;
                touchAt = System.currentTimeMillis();
                setExpanded(true);
            }
            String t = DshWork.doneTitle();
            cardTitle.setText(t == null || t.isEmpty() ? "DSH 任务" : t);
            int s = DshWork.doneSeconds();
            cardSub.setText((s > 0 ? "用时 " + human(s) + " · " : "") + "点开看结果");
            pig.setAlpha(0.55f);
        } else {
            if (expanded) setExpanded(false);
            rowTitle.setText(DshWork.runningCount() > 1
                    ? "DSH 工作中 · " + DshWork.runningCount() + " 个"
                    : "DSH 工作中");
            String t = DshWork.title();
            rowSub.setText(t == null || t.isEmpty() ? "任务进行中" : t);
            rowTime.setText(Ui.time(DshWork.elapsedSeconds() * 1000L));
            pig.setAlpha(1f);
        }
    }

    private String human(int s) {
        if (s < 60) return s + " 秒";
        int m = s / 60, r = s % 60;
        if (m < 60) return r == 0 ? m + " 分钟" : m + " 分 " + r + " 秒";
        return (m / 60) + " 小时 " + (m % 60) + " 分";
    }

    private void showSelf() {
        visible = true;
        setVisibility(VISIBLE);
        setAlpha(0f);
        setTranslationY(-dp(16));
        animate().alpha(1f).translationY(0f).setDuration(220)
                .setInterpolator(new DecelerateInterpolator()).start();
    }

    private void hideSelf() {
        visible = false;
        if (expanded) setExpanded(false);
        lastDoneAt = -1;
        animate().alpha(0f).translationY(-dp(12)).setDuration(160)
                .withEndAction(() -> setVisibility(GONE)).start();
    }

    private void setExpanded(boolean on) {
        if (expanded == on) return;
        expanded = on;
        touchAt = System.currentTimeMillis();
        final int w0 = lp.width > 0 ? lp.width : dp(W_PILL);
        final int h0 = lp.height > 0 ? lp.height : dp(H_PILL);
        final int w1 = dp(on ? W_CARD : W_PILL);
        final int h1 = dp(on ? H_CARD : H_PILL);
        if (on) { card.setAlpha(0f); card.setVisibility(VISIBLE); }
        else { row.setVisibility(VISIBLE); row.setAlpha(1f); }

        ValueAnimator va = ValueAnimator.ofFloat(0f, 1f);
        va.setDuration(230);
        va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            lp.width = (int) (w0 + (w1 - w0) * f);
            lp.height = (int) (h0 + (h1 - h0) * f);
            setBackground(round(0xFF101114, 0x33C9A26B, 20f + 3f * f));
            try { wm.updateViewLayout(this, lp); } catch (Exception ignored) {}
            if (on) {
                card.setAlpha(f);
                row.setAlpha(1f - f);
                if (f > 0.55f) row.setVisibility(GONE);
            } else {
                card.setAlpha(1f - f);
                if (f > 0.45f) card.setVisibility(GONE);
            }
        });
        va.start();
    }

    /** 呼吸点：干活时一圈一圈往外扩，完成时压成静止的绿点。 */
    private static final class PulseDot extends View {
        private final Paint core = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active = true;
        private float phase;

        PulseDot(Context c) {
            super(c);
            core.setColor(0xFFE8825A);
            ring.setStyle(Paint.Style.STROKE);
            ring.setStrokeWidth(Math.max(1.5f, 1.6f * c.getResources().getDisplayMetrics().density));
            ring.setColor(0x66E8825A);
        }

        void setActive(boolean a) {
            if (active == a) return;
            active = a;
            core.setColor(a ? 0xFFE8825A : 0xFF6FBF9A);
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float r = Math.min(w, h) * 0.19f;
            if (active) {
                phase += 0.05f;
                if (phase > 1f) phase -= 1f;
                float rr = r + (Math.min(w, h) / 2f - r) * phase;
                ring.setAlpha((int) (255 * (1f - phase) * 0.55f));
                cv.drawCircle(cx, cy, rr, ring);
                postInvalidateDelayed(60);
            }
            cv.drawCircle(cx, cy, r, core);
        }
    }
}
