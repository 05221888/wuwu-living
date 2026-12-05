package com.wuwu.dafeizhu;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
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
import android.widget.ProgressBar;
import android.widget.TextView;

/**
 * 音乐灵动岛（系统悬浮窗版）。
 * 由 IslandService 走 WindowManager 挂成 TYPE_APPLICATION_OVERLAY，
 * 所以 App 退到后台、切到别的应用，胶囊依旧挂在屏幕顶部。
 * 收起是一枚黑胶囊（音柱 + 曲名 + 暂停键），点开是播放卡（上一首/暂停/下一首 + 进度）。
 */
final class MusicIsland extends FrameLayout {

    private static final int W_PILL = 208;
    private static final int H_PILL = 42;
    private static final int W_CARD = 300;
    private static final int H_CARD = 152;

    private final WindowManager wm;
    final WindowManager.LayoutParams lp;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private final LinearLayout row, card;
    private final TextView rowTitle, rowGlyph;
    private final TextView cardTitle, cardArtist, cardTime;
    private final ProgressBar bar;
    private final TextView btnPrev, btnPlay, btnNext;
    private final Bars bars;

    private boolean expanded;
    private boolean visible;
    private long touchAt;
    private String lastKey = "";

    MusicIsland(Context c, WindowManager wm, WindowManager.LayoutParams lp) {
        super(c);
        this.wm = wm;
        this.lp = lp;
        setVisibility(GONE);
        setBackground(round(0xF20E0F12, 0x33C9A26B, H_PILL / 2f));

        row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), 0, dp(10), 0);
        addView(row, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        bars = new Bars(c);
        row.addView(bars, new LinearLayout.LayoutParams(dp(20), dp(18)));

        rowTitle = new TextView(c);
        rowTitle.setTextColor(0xFFF3EDE3);
        rowTitle.setTextSize(13f);
        rowTitle.setSingleLine(true);
        rowTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tp.leftMargin = dp(10);
        tp.rightMargin = dp(6);
        row.addView(rowTitle, tp);

        rowGlyph = new TextView(c);
        rowGlyph.setText("❚❚");
        rowGlyph.setTextSize(12f);
        rowGlyph.setTextColor(Ui.BRASS);
        rowGlyph.setGravity(Gravity.CENTER);
        rowGlyph.setPadding(dp(8), dp(6), dp(4), dp(6));
        row.addView(rowGlyph);
        rowGlyph.setOnClickListener(v -> {
            NowPlaying.toggle();
            touchAt = System.currentTimeMillis();
            ui.postDelayed(this::syncNow, 150);
        });

        card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(12), dp(16), dp(10));
        card.setVisibility(GONE);
        addView(card, new LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout top = new LinearLayout(c);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        card.addView(top, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        top.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        cardTitle = new TextView(c);
        cardTitle.setTextColor(0xFFF3EDE3);
        cardTitle.setTextSize(14.5f);
        cardTitle.setTypeface(Typeface.DEFAULT_BOLD);
        cardTitle.setSingleLine(true);
        cardTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        col.addView(cardTitle);

        cardArtist = new TextView(c);
        cardArtist.setTextColor(Ui.MUTED);
        cardArtist.setTextSize(11f);
        cardArtist.setSingleLine(true);
        LinearLayout.LayoutParams al = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        al.topMargin = dp(3);
        col.addView(cardArtist, al);

        TextView fold = new TextView(c);
        fold.setText("⌄");
        fold.setTextSize(16f);
        fold.setTextColor(Ui.MUTED);
        fold.setGravity(Gravity.CENTER);
        fold.setPadding(dp(8), 0, dp(2), dp(6));
        top.addView(fold);
        fold.setOnClickListener(v -> setExpanded(false));

        bar = new ProgressBar(c, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        bar.setProgressTintList(ColorStateList.valueOf(Ui.BRASS));
        bar.setProgressBackgroundTintList(ColorStateList.valueOf(0x33FFFFFF));
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3));
        bl.topMargin = dp(8);
        card.addView(bar, bl);

        cardTime = new TextView(c);
        cardTime.setTextColor(Ui.FAINT);
        cardTime.setTextSize(10.5f);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tl.topMargin = dp(4);
        card.addView(cardTime, tl);

        LinearLayout ctrl = new LinearLayout(c);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ctl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        ctl.topMargin = dp(2);
        card.addView(ctrl, ctl);

        btnPrev = glyph("◀◀", 15f);
        btnPlay = glyph("❚❚", 17f);
        btnNext = glyph("▶▶", 15f);
        ctrl.addView(btnPrev, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        ctrl.addView(btnPlay, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        ctrl.addView(btnNext, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnPrev.setOnClickListener(v -> { NowPlaying.prev(); bump(); });
        btnPlay.setOnClickListener(v -> { NowPlaying.toggle(); bump(); });
        btnNext.setOnClickListener(v -> { NowPlaying.next(); bump(); });

        setOnClickListener(v -> {
            if (!expanded) setExpanded(true);
        });
    }

    private void bump() {
        touchAt = System.currentTimeMillis();
        ui.postDelayed(this::syncNow, 150);
    }

    private TextView glyph(String s, float size) {
        TextView t = new TextView(getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(0xFFEFE9DF);
        t.setGravity(Gravity.CENTER);
        return t;
    }

    private GradientDrawable round(int fill, int stroke, float radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fill);
        d.setCornerRadius(dp(radius));
        d.setStroke(Math.max(1, dp(1)), stroke);
        return d;
    }

    private int dp(float v) { return Ui.dp(getContext(), v); }

    /** 服务每 500ms 调一次：同步文案/进度，决定显示还是收起。 */
    void syncNow() {
        if (!NowPlaying.alive() || NowPlaying.suppressed()) {
            if (visible) hideSelf();
            return;
        }
        String key = NowPlaying.title + "|" + NowPlaying.artist;
        if (!key.equals(lastKey)) { lastKey = key; touchAt = System.currentTimeMillis(); }

        rowTitle.setText(NowPlaying.title);
        cardTitle.setText(NowPlaying.title);
        cardArtist.setText(NowPlaying.artist == null || NowPlaying.artist.isEmpty() ? "未知歌手" : NowPlaying.artist);
        rowGlyph.setText(NowPlaying.playing ? "❚❚" : "▶");
        btnPlay.setText(NowPlaying.playing ? "❚❚" : "▶");
        bars.setActive(NowPlaying.playing);

        int d = NowPlaying.dur, p = NowPlaying.pos;
        bar.setProgress(d > 0 ? (int) (1000L * Math.min(p, d) / d) : 0);
        cardTime.setText(Ui.time(p) + "  /  " + Ui.time(d));

        if (!visible) showSelf();
        if (expanded && System.currentTimeMillis() - touchAt > 5000) setExpanded(false);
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
        va.setDuration(240);
        va.setInterpolator(new DecelerateInterpolator());
        va.addUpdateListener(an -> {
            float f = (float) an.getAnimatedValue();
            lp.width = (int) (w0 + (w1 - w0) * f);
            lp.height = (int) (h0 + (h1 - h0) * f);
            setBackground(round(0xF20E0F12, 0x33C9A26B, (H_PILL / 2f) + ((H_CARD - H_PILL) / 2f) * f));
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

    /** 三根跳动的音柱，暂停时压平。 */
    private static final class Bars extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private boolean active;
        private float phase;

        Bars(Context c) {
            super(c);
            paint.setColor(Ui.BRASS);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(2f, 3f * c.getResources().getDisplayMetrics().density));
        }

        void setActive(boolean a) {
            if (active == a) return;
            active = a;
            invalidate();
        }

        @Override protected void onDraw(Canvas cv) {
            float w = getWidth(), h = getHeight();
            float bw = w / 6f;
            phase += 0.22f;
            for (int i = 0; i < 3; i++) {
                float base = active
                        ? 0.35f + 0.65f * Math.abs((float) Math.sin(phase + i * 1.3f))
                        : 0.22f;
                float bh = h * base;
                float cx = bw + i * bw * 2f;
                cv.drawLine(cx, (h - bh) / 2f, cx, (h + bh) / 2f, paint);
            }
            if (active) postInvalidateDelayed(110);
        }
    }
}
