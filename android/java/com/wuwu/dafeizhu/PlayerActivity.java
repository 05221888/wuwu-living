package com.wuwu.dafeizhu;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

public class PlayerActivity extends Activity {

    private TextView title, artist, curTime, totalTime, play;
    private SeekBar seek;
    private boolean dragging;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        if (MusicService.current() == null) {
            Toast.makeText(this, "还没选歌", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        root.setPadding(Ui.dp(this, 22), Ui.dp(this, 10), Ui.dp(this, 22), Ui.dp(this, 18));

        // 收起
        TextView down = new TextView(this);
        down.setText("收起");
        down.setTextColor(Ui.MUTED);
        down.setTextSize(12);
        down.setGravity(Gravity.CENTER);
        down.setBackground(Ui.pill(this, Ui.CARD, 0x1FF1ECE2));
        down.setOnClickListener(v -> finish());
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 34));
        dLp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(down, dLp);

        // 封面
        LinearLayout cover = new LinearLayout(this);
        cover.setOrientation(LinearLayout.VERTICAL);
        cover.setGravity(Gravity.CENTER);
        cover.setBackground(Ui.round(this, Ui.CARD, 0x26C9A26B, 22));
        LinearLayout.LayoutParams cLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        cLp.topMargin = Ui.dp(this, 18);
        root.addView(cover, cLp);

        ImageView pig = new ImageView(this);
        int id = getResources().getIdentifier("loading_pig", "drawable", getPackageName());
        if (id != 0) pig.setImageResource(id);
        pig.setAlpha(0.92f);
        cover.addView(pig, new LinearLayout.LayoutParams(Ui.dp(this, 132), Ui.dp(this, 132)));

        TextView badge = new TextView(this);
        badge.setText("大肥猪 · 本机播放");
        badge.setTextColor(Ui.BRASS);
        badge.setTextSize(11);
        badge.setLetterSpacing(0.14f);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.topMargin = Ui.dp(this, 14);
        cover.addView(badge, bLp);

        // 标题
        title = new TextView(this);
        title.setTextColor(Ui.INK);
        title.setTextSize(21);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        title.setMarqueeRepeatLimit(-1);
        title.setSelected(true);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = Ui.dp(this, 20);
        root.addView(title, tLp);

        artist = new TextView(this);
        artist.setTextColor(Ui.MUTED);
        artist.setTextSize(12);
        artist.setSingleLine(true);
        artist.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = Ui.dp(this, 6);
        root.addView(artist, aLp);

        // 进度
        seek = new SeekBar(this);
        seek.setProgressTintList(ColorStateList.valueOf(Ui.BRASS));
        seek.setProgressBackgroundTintList(ColorStateList.valueOf(0x33F1ECE2));
        seek.setThumbTintList(ColorStateList.valueOf(Ui.BRASS));
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        skLp.topMargin = Ui.dp(this, 14);
        root.addView(seek, skLp);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) curTime.setText(Ui.time(progress));
            }
            @Override public void onStartTrackingTouch(SeekBar sb) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                MusicService.seek(sb.getProgress());
            }
        });

        LinearLayout times = new LinearLayout(this);
        times.setOrientation(LinearLayout.HORIZONTAL);
        root.addView(times, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        curTime = new TextView(this);
        curTime.setTextColor(Ui.FAINT);
        curTime.setTextSize(10.5f);
        times.addView(curTime, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        totalTime = new TextView(this);
        totalTime.setTextColor(Ui.FAINT);
        totalTime.setTextSize(10.5f);
        totalTime.setGravity(Gravity.END);
        times.addView(totalTime);

        // 控制
        LinearLayout ctrl = new LinearLayout(this);
        ctrl.setOrientation(LinearLayout.HORIZONTAL);
        ctrl.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams ctLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctLp.topMargin = Ui.dp(this, 16);
        root.addView(ctrl, ctLp);

        TextView prev = icon("⏮", 22, Ui.MUTED, 0x1FF1ECE2);
        prev.setOnClickListener(v -> MusicService.prevTrack());
        ctrl.addView(prev, new LinearLayout.LayoutParams(Ui.dp(this, 58), Ui.dp(this, 58)));

        play = icon("▶", 24, Ui.BG, 0);
        play.setBackground(Ui.pill(this, Ui.BRASS, 0));
        play.setOnClickListener(v -> {
            MusicService.toggle();
            ui.postDelayed(this::sync, 120);
        });
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(Ui.dp(this, 68), Ui.dp(this, 68));
        pLp.leftMargin = Ui.dp(this, 18);
        pLp.rightMargin = Ui.dp(this, 18);
        ctrl.addView(play, pLp);

        TextView next = icon("⏭", 22, Ui.MUTED, 0x1FF1ECE2);
        next.setOnClickListener(v -> MusicService.nextTrack());
        ctrl.addView(next, new LinearLayout.LayoutParams(Ui.dp(this, 58), Ui.dp(this, 58)));

        TextView hint = new TextView(this);
        hint.setText("退到后台也会继续放 · 通知栏可切歌");
        hint.setTextColor(Ui.FAINT);
        hint.setTextSize(10.5f);
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = Ui.dp(this, 18);
        root.addView(hint, hLp);

        setContentView(root);
        ui.post(tick);
    }

    private TextView icon(String text, float size, int color, int stroke) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(size);
        t.setTextColor(color);
        t.setGravity(Gravity.CENTER);
        if (stroke != 0) t.setBackground(Ui.circle(this, stroke, 0x1FF1ECE2));
        return t;
    }

    private void sync() {
        MediaItem cur = MusicService.current();
        if (cur == null) {
            finish();
            return;
        }
        title.setText(cur.title);
        artist.setText(cur.artist);
        int dur = MusicService.duration();
        if (dur > 0) {
            seek.setMax(dur);
            totalTime.setText(Ui.time(dur));
            if (!dragging) {
                int pos = MusicService.position();
                seek.setProgress(Math.min(pos, dur));
                curTime.setText(Ui.time(pos));
            }
        }
        play.setText(MusicService.isPlaying() ? "❚❚" : "▶");
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            sync();
            ui.postDelayed(this, 500);
        }
    };

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(tick);
        super.onDestroy();
    }
}
