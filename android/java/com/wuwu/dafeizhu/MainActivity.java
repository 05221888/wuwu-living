package com.wuwu.dafeizhu;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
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

/** 首页：在线听音乐 / 在线看视频 / 搜磁力。 */
public class MainActivity extends Activity {

    private static final int TAB_MUSIC = 0;
    private static final int TAB_VOD = 1;

    private int tab = TAB_MUSIC;
    private int level = 0; // 0 = 搜索结果，1 = 某部片的剧集

    private boolean busy;
    private String query = "";

    private final List<MusicApi.Song> songs = new ArrayList<>();
    private final List<VodApi.Drama> dramas = new ArrayList<>();
    private VodApi.Drama openDrama;
    private final List<VodApi.Ep> eps = new ArrayList<>();

    private final List<String> titles = new ArrayList<>();
    private final List<String> subs = new ArrayList<>();
    private final List<String> tails = new ArrayList<>();

    private TextView segMusic, segVod, count, empty, miniTitle, miniSub, miniPlay;
    private EditText search;
    private TextView go;
    private ListView list;
    private LinearLayout mini;
    private View miniBar;
    private ItemAdapter adapter;
    private long lastTrackId = -1;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        build();
        IslandService.ensure(this);
        // 前台标记：App 在前台时不重复显示（页面自己有控件），退到后台由服务接管显示
        MusicService.listener = () -> runOnUiThread(this::syncMini);
        ui.post(tick);
        switchTab(TAB_MUSIC);

        // 方便外部带词进来（也给自己调试用）
        String q = getIntent() == null ? null : getIntent().getStringExtra("q");
        String wantTab = getIntent() == null ? null : getIntent().getStringExtra("tab");
        if ("vod".equals(wantTab)) switchTab(TAB_VOD);
        if (q != null && !q.isEmpty()) {
            search.setText(q);
            ui.postDelayed(this::doSearch, 300);
        }
    }

    // ───────────────────────── 界面 ─────────────────────────

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        final int pad = Ui.dp(this, 18);
        root.setPadding(pad, Ui.dp(this, 12), pad, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView pig = new ImageView(this);
        int id = getResources().getIdentifier("loading_pig", "drawable", getPackageName());
        if (id != 0) pig.setImageResource(id);
        head.addView(pig, new LinearLayout.LayoutParams(Ui.dp(this, 42), Ui.dp(this, 42)));

        LinearLayout titlesBox = new LinearLayout(this);
        titlesBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(this, 12);
        head.addView(titlesBox, tl);

        TextView title = new TextView(this);
        title.setText("大肥猪");
        title.setTextColor(Ui.INK);
        title.setTextSize(19);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.06f);
        titlesBox.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("在线听歌看片 · 不用电脑");
        subtitle.setTextColor(Ui.MUTED);
        subtitle.setTextSize(11);
        subtitle.setLetterSpacing(0.04f);
        titlesBox.addView(subtitle);

        TextView magnet = new TextView(this);
        magnet.setText("磁力");
        magnet.setTextColor(Ui.MUTED);
        magnet.setTextSize(12);
        magnet.setPadding(Ui.dp(this, 10), Ui.dp(this, 9), Ui.dp(this, 10), Ui.dp(this, 9));
        magnet.setBackground(Ui.pill(this, Ui.CARD, 0x1FF1ECE2));
        magnet.setOnClickListener(v -> startActivity(new Intent(this, MagnetActivity.class)));
        head.addView(magnet);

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
        segVod = segButton("看视频");
        seg.addView(segMusic, new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f));
        seg.addView(segVod, new LinearLayout.LayoutParams(0, Ui.dp(this, 38), 1f));
        segMusic.setOnClickListener(v -> switchTab(TAB_MUSIC));
        segVod.setOnClickListener(v -> switchTab(TAB_VOD));

        // 搜索行
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.topMargin = Ui.dp(this, 12);
        root.addView(row, rl);

        search = new EditText(this);
        search.setHint("搜歌名、歌手");
        search.setHintTextColor(Ui.FAINT);
        search.setTextColor(Ui.INK);
        search.setTextSize(13);
        search.setSingleLine(true);
        search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setBackground(Ui.round(this, Ui.CARD2, 0x1FF1ECE2, 12));
        search.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        row.addView(search, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) {}
            @Override public void afterTextChanged(Editable s) {
                query = s.toString().trim();
            }
        });
        search.setOnEditorActionListener((v, actionId, event) -> {
            doSearch();
            return true;
        });

        go = new TextView(this);
        go.setText("搜");
        go.setTextColor(Ui.BG);
        go.setTextSize(13);
        go.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.pill(this, Ui.BRASS, 0));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(Ui.dp(this, 56), Ui.dp(this, 44));
        gl.leftMargin = Ui.dp(this, 8);
        row.addView(go, gl);
        go.setOnClickListener(v -> doSearch());

        // 状态行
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
        tip.setText("在线源");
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
            if (busy || position < 0 || position >= titles.size()) return;
            if (tab == TAB_MUSIC) playSong(position);
            else if (level == 0) openDrama(position);
            else playEpisode(position);
        });
        stage.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextColor(Ui.MUTED);
        empty.setTextSize(13);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(Ui.dp(this, 4), 1f);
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
        Ui.fitSystemBars(root, pad, Ui.dp(this, 12), pad, 0, true);
        Ui.lightBars(this);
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
        level = 0;
        if (which == TAB_MUSIC) {
            segMusic.setTextColor(Ui.BG);
            segMusic.setBackground(Ui.pill(this, Ui.BRASS, 0));
            segVod.setTextColor(Ui.MUTED);
            segVod.setBackground(Ui.pill(this, Color.TRANSPARENT, 0));
            search.setHint("搜歌名、歌手");
        } else {
            segVod.setTextColor(Ui.BG);
            segVod.setBackground(Ui.pill(this, Ui.BRASS, 0));
            segMusic.setTextColor(Ui.MUTED);
            segMusic.setBackground(Ui.pill(this, Color.TRANSPARENT, 0));
            search.setHint("搜片名");
        }
        renderList();
    }

    // ───────────────────────── 搜索 ─────────────────────────

    private void doSearch() {
        hideKeyboard();
        String q = search.getText().toString().trim();
        if (q.isEmpty()) {
            Toast.makeText(this, tab == TAB_MUSIC ? "先写个歌名" : "先写个片名", Toast.LENGTH_SHORT).show();
            return;
        }
        if (busy) return;
        busy = true;
        level = 0;
        query = q;
        titles.clear();
        subs.clear();
        tails.clear();
        adapter.notifyDataSetChanged();
        empty.setVisibility(View.VISIBLE);
        empty.setText(tab == TAB_MUSIC ? "正在搜「" + q + "」…" : "几个源一起找「" + q + "」…");
        count.setText("搜索中…");
        go.setAlpha(0.5f);

        final int which = tab;
        new Thread(() -> {
            if (which == TAB_MUSIC) {
                try {
                    List<MusicApi.Song> got = MusicApi.search(q);
                    ui.post(() -> {
                        busy = false;
                        go.setAlpha(1f);
                        songs.clear();
                        songs.addAll(got);
                        level = 0;
                        renderList();
                    });
                } catch (Throwable t) {
                    postErr(msg(t), "搜歌失败，换个网络再试");
                }
            } else {
                try {
                    List<VodApi.Drama> got = VodApi.search(q);
                    ui.post(() -> {
                        busy = false;
                        go.setAlpha(1f);
                        dramas.clear();
                        dramas.addAll(got);
                        level = 0;
                        renderList();
                    });
                } catch (Throwable t) {
                    postErr(msg(t), "搜片失败，换个网络再试");
                }
            }
        }, "search").start();
    }

    private void postErr(String detail, String hint) {
        ui.post(() -> {
            busy = false;
            go.setAlpha(1f);
            count.setText("没搜成");
            empty.setVisibility(View.VISIBLE);
            empty.setText(hint + (detail == null ? "" : "\n" + detail));
        });
    }

    private static String msg(Throwable t) {
        return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
    }

    // ───────────────────────── 列表 ─────────────────────────

    private void renderList() {
        titles.clear();
        subs.clear();
        tails.clear();
        if (tab == TAB_MUSIC) {
            for (MusicApi.Song s : songs) {
                titles.add(s.name);
                subs.add((s.artist.isEmpty() ? "未知歌手" : s.artist)
                        + (s.album.isEmpty() ? "" : " · " + s.album));
                tails.add("");
            }
            count.setText(songs.isEmpty() ? "还没有歌" : songs.size() + " 首");
            empty.setVisibility(songs.isEmpty() ? View.VISIBLE : View.GONE);
            if (songs.isEmpty()) {
                empty.setText("搜歌名、歌手\n点一首就开始放，在线听");
            }
        } else if (level == 0) {
            for (VodApi.Drama d : dramas) {
                titles.add(d.name);
                subs.add(d.sub());
                tails.add("");
            }
            count.setText(dramas.isEmpty() ? "还没有片" : dramas.size() + " 部");
            empty.setVisibility(dramas.isEmpty() ? View.VISIBLE : View.GONE);
            if (dramas.isEmpty()) {
                empty.setText("搜片名\n几个源一起找，点开选线路");
            }
        } else {
            for (VodApi.Ep e : eps) {
                titles.add(e.name);
                subs.add(e.site);
                tails.add("");
            }
            count.setText(openDrama == null ? "" : openDrama.name);
            empty.setVisibility(eps.isEmpty() ? View.VISIBLE : View.GONE);
            if (eps.isEmpty()) {
                empty.setText("这部没解析出集数\n返回换一部");
            }
        }
        adapter.notifyDataSetChanged();
        if (!titles.isEmpty()) list.setSelection(0);
        if (mini.getVisibility() == View.VISIBLE) syncMini();
    }

    private void openDrama(int pos) {
        if (pos < 0 || pos >= dramas.size()) return;
        openDrama = dramas.get(pos);
        eps.clear();
        eps.addAll(VodApi.episodes(openDrama));
        level = 1;
        renderList();
    }

    private void playSong(int pos) {
        if (pos < 0 || pos >= songs.size()) return;
        List<MediaItem> queue = new ArrayList<>();
        for (MusicApi.Song s : songs) {
            MediaItem m = new MediaItem();
            m.title = s.name;
            m.artist = s.artist;
            m.musicId = s.id;
            m.cover = s.cover;
            m.url = "";
            queue.add(m);
        }
        MusicService.play(this, queue, pos);
        ui.postDelayed(this::syncMini, 400);
    }

    private void playEpisode(int pos) {
        if (pos < 0 || pos >= eps.size() || busy) return;
        final VodApi.Ep ep = eps.get(pos);
        busy = true;
        count.setText("正在解析「" + ep.name + "」…");
        new Thread(() -> {
            final String url = VodApi.resolve(ep);
            ui.post(() -> {
                busy = false;
                count.setText(openDrama == null ? "" : openDrama.name);
                if (url == null) {
                    Toast.makeText(this, "这条线路解析不出播放地址，换一条", Toast.LENGTH_LONG).show();
                    return;
                }
                startActivity(new Intent(this, VideoActivity.class)
                        .putExtra("url", url)
                        .putExtra("title", (openDrama == null ? "" : openDrama.name) + " · " + ep.name));
            });
        }, "resolve").start();
    }

    @Override
    public void onBackPressed() {
        if (tab == TAB_VOD && level == 1) {
            level = 0;
            renderList();
            return;
        }
        super.onBackPressed();
    }

    // ───────────────────────── 迷你条 ─────────────────────────

    private void syncMini() {
        MediaItem cur = MusicService.current();
        if (cur == null) {
            mini.setVisibility(View.GONE);
            lastTrackId = -1;
            return;
        }
        mini.setVisibility(View.VISIBLE);
        miniTitle.setText(cur.title);
        miniSub.setText((cur.artist == null ? "" : cur.artist) + " · " + Ui.time(MusicService.duration()));
        miniPlay.setText(MusicService.isPlaying() ? "❚❚" : "▶");
        lastTrackId = cur.id;
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (mini.getVisibility() == View.VISIBLE) {
                MediaItem cur = MusicService.current();
                miniSub.setText((cur == null || cur.artist == null ? "" : cur.artist)
                        + " · " + Ui.time(MusicService.duration()));
            }
            ui.postDelayed(this, 1000);
        }
    };

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(search.getWindowToken(), 0);
    }

    private final class ItemAdapter extends BaseAdapter {
        @Override public int getCount() { return titles.size(); }
        @Override public Object getItem(int i) { return titles.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout row;
            TextView icon, t1, t2, tail;
            if (convert == null) {
                row = new LinearLayout(MainActivity.this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(Ui.dp(MainActivity.this, 14), Ui.dp(MainActivity.this, 12),
                        Ui.dp(MainActivity.this, 14), Ui.dp(MainActivity.this, 12));
                row.setBackground(Ui.round(MainActivity.this, Ui.CARD, 0x1FF1ECE2, 12));

                icon = new TextView(MainActivity.this);
                icon.setTextSize(15);
                icon.setGravity(Gravity.CENTER);
                icon.setTextColor(Ui.BRASS);
                icon.setBackground(Ui.round(MainActivity.this, 0x1AC9A26B, 0x33C9A26B, 10));
                row.addView(icon, new LinearLayout.LayoutParams(
                        Ui.dp(MainActivity.this, 38), Ui.dp(MainActivity.this, 38)));

                LinearLayout text = new LinearLayout(MainActivity.this);
                text.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                tLp.leftMargin = Ui.dp(MainActivity.this, 12);
                row.addView(text, tLp);

                t1 = new TextView(MainActivity.this);
                t1.setTextColor(Ui.INK);
                t1.setTextSize(13.5f);
                t1.setSingleLine(true);
                t1.setEllipsize(android.text.TextUtils.TruncateAt.END);
                text.addView(t1);

                t2 = new TextView(MainActivity.this);
                t2.setTextColor(Ui.FAINT);
                t2.setTextSize(10.5f);
                t2.setSingleLine(true);
                t2.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                l2.topMargin = Ui.dp(MainActivity.this, 3);
                text.addView(t2, l2);

                tail = new TextView(MainActivity.this);
                tail.setTextColor(Ui.MUTED);
                tail.setTextSize(11);
                row.addView(tail);

                LinearLayout wrap = new LinearLayout(MainActivity.this);
                wrap.setPadding(0, Ui.dp(MainActivity.this, 3), 0, Ui.dp(MainActivity.this, 3));
                wrap.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                wrap.setTag(new TextView[]{icon, t1, t2, tail});
                convert = wrap;
            }
            TextView[] v = (TextView[]) convert.getTag();
            v[0].setText(tab == TAB_MUSIC ? "音" : "\u25B6\uFE0E");
            v[1].setText(titles.get(position));
            v[2].setText(subs.get(position));
            v[3].setText(tails.get(position));
            return convert;
        }
    }
}
