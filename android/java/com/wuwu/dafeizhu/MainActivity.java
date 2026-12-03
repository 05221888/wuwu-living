package com.wuwu.dafeizhu;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

public class MainActivity extends Activity {

    private static final int REQ = 21;

    private final ArrayList<MediaItem> music = new ArrayList<>();
    private final ArrayList<MediaItem> videos = new ArrayList<>();
    private final ArrayList<MediaItem> shown = new ArrayList<>();

    private int tab = 0;
    private boolean granted;
    private boolean loading;

    private TextView segMusic, segVideo, count, empty, miniTitle, miniSub, miniPlay;
    private EditText search;
    private ListView list;
    private LinearLayout mini;
    private View miniBar;
    private ItemAdapter adapter;
    private String query = "";
    private long lastTrackId = -1;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        build();

        MusicService.listener = () -> runOnUiThread(this::syncMini);

        granted = hasPerm();
        if (granted) load();
        else askPerm();

        ui.post(tick);
    }

    // ───────────────────────── 界面 ─────────────────────────

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, Ui.dp(this, 12), pad, 0);

        // 顶栏
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView pig = new ImageView(this);
        int id = getResources().getIdentifier("loading_pig", "drawable", getPackageName());
        if (id != 0) pig.setImageResource(id);
        head.addView(pig, new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tLp.leftMargin = Ui.dp(this, 12);
        head.addView(titles, tLp);

        TextView title = new TextView(this);
        title.setText("大肥猪");
        title.setTextColor(Ui.INK);
        title.setTextSize(19);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.06f);
        titles.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("本机播放 · 不用电脑");
        subtitle.setTextColor(Ui.MUTED);
        subtitle.setTextSize(11);
        subtitle.setLetterSpacing(0.04f);
        titles.addView(subtitle);

        TextView magnet = new TextView(this);
        magnet.setText("磁力");
        magnet.setTextColor(Ui.MUTED);
        magnet.setTextSize(12);
        magnet.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        magnet.setBackground(Ui.pill(this, Ui.CARD, 0x1FF1ECE2));
        magnet.setOnClickListener(v -> startActivity(new Intent(this, MagnetActivity.class)));
        LinearLayout.LayoutParams mgLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mgLp.rightMargin = Ui.dp(this, 6);
        head.addView(magnet, mgLp);

        TextView scan = new TextView(this);
        scan.setText("重新扫描");
        scan.setTextColor(Ui.BRASS);
        scan.setTextSize(12);
        scan.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        scan.setBackground(Ui.pill(this, 0x14C9A26B, 0x40C9A26B));
        scan.setOnClickListener(v -> {
            if (!granted) askPerm();
            else load();
        });
        head.addView(scan);

        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 音乐 / 视频
        LinearLayout seg = new LinearLayout(this);
        seg.setOrientation(LinearLayout.HORIZONTAL);
        seg.setBackground(Ui.pill(this, Ui.CARD, 0x1FF1ECE2));
        seg.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.topMargin = Ui.dp(this, 16);
        root.addView(seg, segLp);

        segMusic = segButton("听音乐");
        segVideo = segButton("看视频");
        seg.addView(segMusic, new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f));
        seg.addView(segVideo, new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f));
        segMusic.setOnClickListener(v -> switchTab(0));
        segVideo.setOnClickListener(v -> switchTab(1));

        // 搜索
        search = new EditText(this);
        search.setHint("搜歌名、歌手、文件名");
        search.setHintTextColor(Ui.FAINT);
        search.setTextColor(Ui.INK);
        search.setTextSize(13);
        search.setSingleLine(true);
        search.setBackground(Ui.round(this, Ui.CARD2, 0x1FF1ECE2, 12));
        search.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        sLp.topMargin = Ui.dp(this, 12);
        root.addView(search, sLp);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim();
                applyFilter();
            }
        });

        // 统计
        LinearLayout meta = new LinearLayout(this);
        meta.setOrientation(LinearLayout.HORIZONTAL);
        meta.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.topMargin = Ui.dp(this, 12);
        root.addView(meta, mLp);

        count = new TextView(this);
        count.setTextColor(Ui.FAINT);
        count.setTextSize(11);
        count.setLetterSpacing(0.04f);
        meta.addView(count, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tip = new TextView(this);
        tip.setText("只读本机文件");
        tip.setTextColor(Ui.FAINT);
        tip.setTextSize(11);
        meta.addView(tip);

        // 列表
        FrameLayout stage = new FrameLayout(this);
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        stLp.topMargin = Ui.dp(this, 6);
        root.addView(stage, stLp);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setVerticalScrollBarEnabled(false);
        list.setPadding(0, 0, 0, Ui.dp(this, 12));
        list.setClipToPadding(false);
        adapter = new ItemAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id2) -> {
            if (position < 0 || position >= shown.size()) return;
            MediaItem m = shown.get(position);
            if (m.video) {
                startActivity(new Intent(this, VideoActivity.class)
                        .putExtra("path", m.path)
                        .putExtra("uri", m.uri == null ? "" : m.uri.toString())
                        .putExtra("title", m.title));
            } else {
                MusicService.play(this, filteredMusic(), position);
                syncMini();
            }
        });
        stage.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextColor(Ui.MUTED);
        empty.setTextSize(13);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(Ui.dp(this, 4), 1f);
        empty.setVisibility(View.GONE);
        stage.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 迷你播放条
        miniBar = new View(this);
        miniBar.setBackgroundColor(0x1FF1ECE2);

        mini = new LinearLayout(this);
        mini.setOrientation(LinearLayout.HORIZONTAL);
        mini.setGravity(Gravity.CENTER_VERTICAL);
        mini.setBackgroundColor(Ui.CARD);
        mini.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 8), Ui.dp(this, 8));
        mini.setVisibility(View.GONE);
        mini.setOnClickListener(v -> startActivity(new Intent(this, PlayerActivity.class)));

        TextView note = new TextView(this);
        note.setText("音");
        note.setTextColor(Ui.BRASS);
        note.setTextSize(15);
        note.setGravity(Gravity.CENTER);
        note.setBackground(Ui.round(this, 0x1AC9A26B, 0x33C9A26B, 10));
        mini.addView(note, new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));

        LinearLayout mText = new LinearLayout(this);
        mText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mtLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        mtLp.leftMargin = Ui.dp(this, 10);
        mini.addView(mText, mtLp);

        miniTitle = new TextView(this);
        miniTitle.setTextColor(Ui.INK);
        miniTitle.setTextSize(13.5f);
        miniTitle.setSingleLine(true);
        miniTitle.setEllipsize(android.text.TextUtils.TruncateAt.MARQUEE);
        miniTitle.setMarqueeRepeatLimit(-1);
        miniTitle.setSelected(true);
        mText.addView(miniTitle);

        miniSub = new TextView(this);
        miniSub.setTextColor(Ui.FAINT);
        miniSub.setTextSize(10.5f);
        miniSub.setSingleLine(true);
        mText.addView(miniSub);

        miniPlay = new TextView(this);
        miniPlay.setText("▶");
        miniPlay.setTextColor(Ui.BRASS);
        miniPlay.setTextSize(17);
        miniPlay.setGravity(Gravity.CENTER);
        miniPlay.setBackground(Ui.pill(this, 0x14C9A26B, 0x33C9A26B));
        miniPlay.setOnClickListener(v -> {
            MusicService.toggle();
            ui.postDelayed(this::syncMini, 150);
        });
        LinearLayout.LayoutParams mpLp = new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38));
        mpLp.rightMargin = Ui.dp(this, 4);
        mini.addView(miniPlay, mpLp);

        TextView miniNext = new TextView(this);
        miniNext.setText("⏭");
        miniNext.setTextColor(Ui.MUTED);
        miniNext.setTextSize(16);
        miniNext.setGravity(Gravity.CENTER);
        miniNext.setOnClickListener(v -> MusicService.nextTrack());
        mini.addView(miniNext, new LinearLayout.LayoutParams(Ui.dp(this, 40), Ui.dp(this, 40)));

        LinearLayout bottom = new LinearLayout(this);
        bottom.setOrientation(LinearLayout.VERTICAL);
        bottom.addView(miniBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.6f))));
        bottom.addView(mini, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 62)));
        root.addView(bottom, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setContentView(root);
        switchTab(0);
        renderEmpty();
    }

    private TextView segButton(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private void switchTab(int which) {
        tab = which;
        if (which == 0) {
            segMusic.setTextColor(Ui.BG);
            segMusic.setBackground(Ui.pill(this, Ui.BRASS, 0));
            segVideo.setTextColor(Ui.MUTED);
            segVideo.setBackground(Ui.pill(this, Color.TRANSPARENT, 0));
        } else {
            segVideo.setTextColor(Ui.BG);
            segVideo.setBackground(Ui.pill(this, Ui.BRASS, 0));
            segMusic.setTextColor(Ui.MUTED);
            segMusic.setBackground(Ui.pill(this, Color.TRANSPARENT, 0));
        }
        search.setHint(which == 0 ? "搜歌名、歌手、文件名" : "搜片名、文件名");
        applyFilter();
    }

    // ───────────────────────── 数据 ─────────────────────────

    private void load() {
        if (loading) return;
        loading = true;
        count.setText("正在扫描本机…");
        empty.setVisibility(View.VISIBLE);
        empty.setText("正在扫描本机音乐和视频…");

        new Thread(() -> {
            MediaLibrary.Result r = MediaLibrary.scan(this);
            runOnUiThread(() -> {
                music.clear();
                music.addAll(r.music);
                videos.clear();
                videos.addAll(r.videos);
                loading = false;
                applyFilter();
                if (!isFinishing()) {
                    Toast.makeText(this, "扫到 " + music.size() + " 首音乐、" + videos.size() + " 个视频",
                            Toast.LENGTH_SHORT).show();
                }
            });
        }, "scan").start();
    }

    private ArrayList<MediaItem> filteredMusic() {
        return new ArrayList<>(shown);
    }

    private void applyFilter() {
        shown.clear();
        List<MediaItem> src = tab == 0 ? music : videos;
        String q = query.toLowerCase();
        for (MediaItem m : src) {
            if (q.isEmpty()
                    || m.title.toLowerCase().contains(q)
                    || (m.artist != null && m.artist.toLowerCase().contains(q))
                    || (m.display != null && m.display.toLowerCase().contains(q))) {
                shown.add(m);
            }
        }
        adapter.notifyDataSetChanged();
        count.setText(tab == 0
                ? (music.isEmpty() ? "还没有音乐" : music.size() + " 首 · " + shown.size() + " 首显示中")
                : (videos.isEmpty() ? "还没有视频" : videos.size() + " 个 · " + shown.size() + " 个显示中"));
        renderEmpty();
        if (mini.getVisibility() == View.VISIBLE) syncMini();
    }

    private void renderEmpty() {
        if (loading) {
            empty.setVisibility(View.VISIBLE);
            return;
        }
        if (!granted) {
            empty.setVisibility(View.VISIBLE);
            empty.setText("需要读取本机媒体\n点这里授权");
            empty.setOnClickListener(v -> askPerm());
            return;
        }
        if (!shown.isEmpty()) {
            empty.setVisibility(View.GONE);
            empty.setOnClickListener(null);
            return;
        }
        empty.setVisibility(View.VISIBLE);
        empty.setOnClickListener(null);
        if (tab == 0) {
            empty.setText(query.isEmpty()
                    ? "本机还没有音乐\n把歌放进「音乐」或「下载」文件夹，再点上边重新扫描"
                    : "没有匹配「" + query + "」的歌");
        } else {
            empty.setText(query.isEmpty()
                    ? "本机还没有视频\n把片子放进「影片」或「下载」文件夹，再点上边重新扫描"
                    : "没有匹配「" + query + "」的视频");
        }
    }

    private void syncMini() {
        MediaItem cur = MusicService.current();
        if (cur == null) {
            mini.setVisibility(View.GONE);
            if (lastTrackId != -1) {
                lastTrackId = -1;
                adapter.notifyDataSetChanged();
            }
            return;
        }
        mini.setVisibility(View.VISIBLE);
        miniTitle.setText(cur.title);
        miniSub.setText((cur.artist == null ? "" : cur.artist) + " · " + Ui.time(MusicService.duration()));
        miniPlay.setText(MusicService.isPlaying() ? "❚❚" : "▶");
        if (cur.id != lastTrackId) {
            lastTrackId = cur.id;
            adapter.notifyDataSetChanged();
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            syncMini();
            ui.postDelayed(this, 700);
        }
    };

    private boolean hasPerm() {
        if (Build.VERSION.SDK_INT >= 33) {
            return checkSelfPermission(Manifest.permission.READ_MEDIA_AUDIO) == PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO) == PackageManager.PERMISSION_GRANTED;
        }
        return checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    private void askPerm() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(new String[]{
                    Manifest.permission.READ_MEDIA_AUDIO,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.POST_NOTIFICATIONS}, REQ);
        } else {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE}, REQ);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        boolean ok = false;
        for (int i = 0; i < Math.min(permissions.length, results.length); i++) {
            if (permissions[i].endsWith("READ_MEDIA_AUDIO")
                    || permissions[i].endsWith("READ_MEDIA_VIDEO")
                    || permissions[i].endsWith("READ_EXTERNAL_STORAGE")) {
                ok = results[i] == PackageManager.PERMISSION_GRANTED;
                if (!ok) break;
            }
        }
        granted = hasPerm();
        if (ok && granted) load();
        else {
            renderEmpty();
            Toast.makeText(this, "没有权限就只能看空列表", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        syncMini();
    }

    @Override
    protected void onDestroy() {
        MusicService.listener = null;
        ui.removeCallbacks(tick);
        super.onDestroy();
    }

    // ───────────────────────── 列表 ─────────────────────────

    private static final class Holder {
        TextView glyph, title, sub, dur;
    }

    private final class ItemAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int i) { return shown.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout row;
            Holder h;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(MainActivity.this, 8), Ui.dp(MainActivity.this, 9),
                        Ui.dp(MainActivity.this, 8), Ui.dp(MainActivity.this, 9));
                row.setBackgroundColor(Color.TRANSPARENT);

                h = new Holder();
                h.glyph = new TextView(MainActivity.this);
                h.glyph.setTextSize(17);
                h.glyph.setGravity(Gravity.CENTER);
                row.addView(h.glyph, new LinearLayout.LayoutParams(Ui.dp(MainActivity.this, 46),
                        Ui.dp(MainActivity.this, 46)));

                LinearLayout texts = new LinearLayout(MainActivity.this);
                texts.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lp.leftMargin = Ui.dp(MainActivity.this, 12);
                lp.rightMargin = Ui.dp(MainActivity.this, 8);
                row.addView(texts, lp);

                h.title = new TextView(MainActivity.this);
                h.title.setTextSize(14.5f);
                h.title.setSingleLine(true);
                h.title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                texts.addView(h.title);

                h.sub = new TextView(MainActivity.this);
                h.sub.setTextSize(11);
                h.sub.setTextColor(Ui.FAINT);
                h.sub.setSingleLine(true);
                h.sub.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                slp.topMargin = Ui.dp(MainActivity.this, 3);
                texts.addView(h.sub, slp);

                h.dur = new TextView(MainActivity.this);
                h.dur.setTextSize(11);
                h.dur.setTextColor(Ui.FAINT);
                h.dur.setGravity(Gravity.END);
                row.addView(h.dur, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

                row.setTag(h);
            } else {
                row = (LinearLayout) convert;
                h = (Holder) row.getTag();
            }

            MediaItem m = shown.get(position);
            MediaItem cur = MusicService.current();
            boolean playing = cur != null && !m.video && cur.id == m.id;

            h.glyph.setText(m.video ? "\u25B6\uFE0E" : "音");
            h.glyph.setTextColor(playing ? Ui.BG : (m.video ? 0xFF9FB4C9 : Ui.BRASS));
            h.glyph.setBackground(Ui.round(MainActivity.this,
                    playing ? Ui.BRASS : (m.video ? 0x149FB4C9 : 0x14C9A26B),
                    playing ? 0 : (m.video ? 0x2E9FB4C9 : 0x2EC9A26B), 10));

            h.title.setText(m.title);
            h.title.setTextColor(playing ? Ui.BRASS : Ui.INK);

            String line = m.video
                    ? (m.size > 0 ? Ui.size(m.size) : "") + (m.duration > 0 ? " · " + Ui.time(m.duration) : "")
                    : m.artist;
            h.sub.setText(line);
            h.dur.setText(m.duration > 0 ? Ui.time(m.duration) : "");
            return row;
        }
    }
}
