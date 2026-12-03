package com.wuwu.dafeizhu;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/** 搜磁力：搜索 → 版本 → 下到手机 → 播放。 */
public class MagnetActivity extends Activity {

    private static final int MODE_RESULTS = 0;
    private static final int MODE_VERSIONS = 1;

    private final ArrayList<String> titles = new ArrayList<>();
    private final ArrayList<String> subs = new ArrayList<>();

    private List<MagnetSource.Hit> hits = new ArrayList<>();
    private List<MagnetSource.Version> versions = new ArrayList<>();

    private int mode = MODE_RESULTS;
    private String keyword = "";
    private boolean busy;

    private EditText input;
    private TextView go, back, title, subtitle, status, empty;
    private ListView list;
    private ItemAdapter adapter;

    private final Handler ui = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        build();

        String incoming = getIntent() == null ? null : getIntent().getStringExtra("magnet");
        if (incoming != null && incoming.startsWith("magnet:")) {
            input.setText(incoming);
            copyText(incoming);
            Toast.makeText(this, "磁力已复制，去下载器里粘贴", Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onBackPressed() {
        if (mode == MODE_VERSIONS) {
            showResults();
            return;
        }
        super.onBackPressed();
    }

    // ───────────────────────── 界面 ─────────────────────────

    private void build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Ui.BG);
        int pad = Ui.dp(this, 18);
        root.setPadding(pad, Ui.dp(this, 12), pad, 0);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);

        back = new TextView(this);
        back.setText("‹");
        back.setTextColor(Ui.MUTED);
        back.setTextSize(24);
        back.setGravity(Gravity.CENTER);
        back.setBackground(Ui.circle(this, Ui.CARD, 0x1FF1ECE2));
        back.setOnClickListener(v -> onBackPressed());
        head.addView(back, new LinearLayout.LayoutParams(Ui.dp(this, 38), Ui.dp(this, 38)));

        LinearLayout titlesBox = new LinearLayout(this);
        titlesBox.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tl.leftMargin = Ui.dp(this, 12);
        head.addView(titlesBox, tl);

        title = new TextView(this);
        title.setText("搜磁力");
        title.setTextColor(Ui.INK);
        title.setTextSize(19);
        title.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.06f);
        titlesBox.addView(title);

        subtitle = new TextView(this);
        subtitle.setText("手机上自己搜，磁力交给下载器");
        subtitle.setTextColor(Ui.MUTED);
        subtitle.setTextSize(11);
        subtitle.setLetterSpacing(0.04f);
        titlesBox.addView(subtitle);

        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 搜索行
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.topMargin = Ui.dp(this, 16);
        root.addView(row, rl);

        input = new EditText(this);
        input.setHint("片名、演员，或粘贴 magnet 链接");
        input.setHintTextColor(Ui.FAINT);
        input.setTextColor(Ui.INK);
        input.setTextSize(13);
        input.setSingleLine(true);
        input.setBackground(Ui.round(this, Ui.CARD2, 0x1FF1ECE2, 12));
        input.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        row.addView(input, new LinearLayout.LayoutParams(0, Ui.dp(this, 44), 1f));

        go = new TextView(this);
        go.setText("搜索");
        go.setTextColor(Ui.BG);
        go.setTextSize(13);
        go.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        go.setGravity(Gravity.CENTER);
        go.setBackground(Ui.pill(this, Ui.BRASS, 0));
        LinearLayout.LayoutParams gl = new LinearLayout.LayoutParams(Ui.dp(this, 62), Ui.dp(this, 44));
        gl.leftMargin = Ui.dp(this, 8);
        row.addView(go, gl);
        go.setOnClickListener(v -> doSearch());

        status = new TextView(this);
        status.setTextColor(Ui.FAINT);
        status.setTextSize(11);
        status.setLetterSpacing(0.03f);
        status.setText("搜片名 → 选版本 → 磁力复制走，用手机下载器下");
        LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sl.topMargin = Ui.dp(this, 12);
        root.addView(status, sl);

        // 列表
        FrameLayout stage = new FrameLayout(this);
        LinearLayout.LayoutParams stl = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        stl.topMargin = Ui.dp(this, 6);
        root.addView(stage, stl);

        list = new ListView(this);
        list.setDivider(null);
        list.setDividerHeight(0);
        list.setVerticalScrollBarEnabled(false);
        list.setPadding(0, 0, 0, Ui.dp(this, 16));
        list.setClipToPadding(false);
        adapter = new ItemAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> {
            if (busy || pos < 0 || pos >= titles.size()) return;
            if (mode == MODE_RESULTS) openVersions(hits.get(pos));
            else pickVersion(versions.get(pos));
        });
        list.setOnItemLongClickListener((p, v, pos, id) -> {
            if (busy || pos < 0 || pos >= titles.size()) return false;
            if (mode == MODE_VERSIONS) copyMagnet(versions.get(pos));
            else copyText(hits.get(pos).title);
            return true;
        });
        stage.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextColor(Ui.MUTED);
        empty.setTextSize(13);
        empty.setGravity(Gravity.CENTER);
        empty.setLineSpacing(Ui.dp(this, 5), 1f);
        empty.setText("输入片名开始搜\n点开结果选一个版本，磁力复制走\n用手机下载器下好，放回「影片」文件夹就能播");
        stage.addView(empty, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
        Ui.fitSystemBars(root, pad, Ui.dp(this, 12), pad, 0, true);
        Ui.lightBars(this);
    }

    // ───────────────────────── 搜索 ─────────────────────────

    private void doSearch() {
        hideKeyboard();
        String q = input.getText().toString().trim();
        if (q.isEmpty()) {
            Toast.makeText(this, "先写个片名", Toast.LENGTH_SHORT).show();
            return;
        }
        if (q.toLowerCase().startsWith("magnet:")) {
            copyText(q);
            openDownloader(q);
            return;
        }
        if (busy) return;
        busy = true;
        keyword = q;
        mode = MODE_RESULTS;
        hits = new ArrayList<>();
        versions = new ArrayList<>();
        titles.clear();
        subs.clear();
        adapter.notifyDataSetChanged();
        empty.setVisibility(View.VISIBLE);
        empty.setText("正在搜「" + q + "」…");
        status.setText("搜索中…");
        go.setAlpha(0.5f);

        new Thread(() -> {
            String err = null;
            List<MagnetSource.Hit> found = new ArrayList<>();
            try {
                found = MagnetSource.search(q);
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final String error = err;
            final List<MagnetSource.Hit> got = found;
            ui.post(() -> {
                busy = false;
                go.setAlpha(1f);
                if (error != null) {
                    status.setText("没搜成");
                    empty.setVisibility(View.VISIBLE);
                    empty.setText("连不上磁力站\n" + error + "\n换个网络再试一次");
                    return;
                }
                hits = got;
                showResults();
                if (got.isEmpty()) {
                    status.setText("「" + keyword + "」没有结果");
                    empty.setVisibility(View.VISIBLE);
                    empty.setText("没搜到「" + keyword + "」\n换个片名、全用中文或英文原名试试");
                }
            });
        }, "search").start();
    }

    private void showResults() {
        mode = MODE_RESULTS;
        title.setText("搜磁力");
        subtitle.setText(hits.isEmpty() ? "搜到磁力，交给手机下载器" : "「" + keyword + "」共 " + hits.size() + " 个");
        status.setText("点一部看有哪些版本 · 长按复制片名");
        titles.clear();
        subs.clear();
        for (MagnetSource.Hit h : hits) {
            titles.add(h.title);
            subs.add("点开看种子版本");
        }
        adapter.notifyDataSetChanged();
        empty.setVisibility(hits.isEmpty() ? View.VISIBLE : View.GONE);
        if (!hits.isEmpty()) {
            list.setSelection(0);
        }
    }

    private void openVersions(MagnetSource.Hit hit) {
        if (busy) return;
        busy = true;
        status.setText("正在打开「" + hit.title + "」…");
        titles.clear();
        subs.clear();
        adapter.notifyDataSetChanged();
        empty.setVisibility(View.VISIBLE);
        empty.setText("正在取种子列表…");
        new Thread(() -> {
            List<MagnetSource.Version> got = new ArrayList<>();
            String err = null;
            try {
                got = MagnetSource.versions(hit.url);
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final List<MagnetSource.Version> listGot = got;
            final String error = err;
            ui.post(() -> {
                busy = false;
                if (error != null || listGot.isEmpty()) {
                    status.setText(error != null ? "没打开这个条目" : "这个条目没有种子");
                    empty.setVisibility(View.VISIBLE);
                    empty.setText(error != null
                            ? "取种子列表失败\n" + error
                            : "这个条目下没有可下的种子\n回去换一部");
                    return;
                }
                versions = listGot;
                java.util.Collections.sort(versions, (a, b) -> Long.compare(bytesOf(a.size), bytesOf(b.size)));
                mode = MODE_VERSIONS;
                title.setText("选版本");
                subtitle.setText(hit.title);
                status.setText("共 " + listGot.size() + " 个版本 · 点一个开始下 · 长按复制磁力");
                titles.clear();
                subs.clear();
                for (MagnetSource.Version v : listGot) {
                    titles.add(v.size.isEmpty() ? v.title : "[" + v.size + "] " + v.title);
                    subs.add("点一下复制磁力 / 用下载器打开");
                }
                adapter.notifyDataSetChanged();
                empty.setVisibility(View.GONE);
                list.setSelection(0);
            });
        }, "versions").start();
    }

    private static long bytesOf(String size) {
        if (size == null || size.length() < 2) return Long.MAX_VALUE;
        String s = size.toUpperCase();
        double mul = 1;
        char unit = s.charAt(s.length() - 2);
        if (unit == 'K') mul = 1024;
        else if (unit == 'M') mul = 1048576;
        else if (unit == 'G') mul = 1073741824L;
        else if (unit == 'T') mul = 1099511627776L;
        else return Long.MAX_VALUE;
        try {
            return (long) (Double.parseDouble(s.substring(0, s.length() - 2)) * mul);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    // ───────────────────────── 取磁力 ─────────────────────────

    private void pickVersion(MagnetSource.Version v) {
        if (busy) return;
        busy = true;
        status.setText("正在取磁力…");
        new Thread(() -> {
            String m = null;
            String err = null;
            try {
                m = MagnetSource.magnet(v.url);
            } catch (Throwable t) {
                err = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }
            final String magnet = m;
            final String error = err;
            ui.post(() -> {
                busy = false;
                status.setText(error == null ? "选一个版本，点开复制磁力" : "这条没取到");
                if (magnet == null) {
                    Toast.makeText(this, error == null ? "这个版本没有磁力链接" : error,
                            Toast.LENGTH_LONG).show();
                    return;
                }
                showMagnetDialog(magnet);
            });
        }, "magnet").start();
    }

    private void showMagnetDialog(String magnet) {
        new android.app.AlertDialog.Builder(this)
                .setTitle("磁力链接")
                .setMessage(magnet)
                .setPositiveButton("复制", (d, w) -> {
                    copyText(magnet);
                    Toast.makeText(this, "已复制，去下载器里粘贴", Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("用下载器打开", (d, w) -> openDownloader(magnet))
                .setNegativeButton("取消", null)
                .show();
    }

    private void openDownloader(String magnet) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(magnet));
            startActivity(Intent.createChooser(i, "用哪个下载"));
        } catch (Throwable t) {
            copyText(magnet);
            Toast.makeText(this, "手机上没装下载器，磁力已复制", Toast.LENGTH_LONG).show();
        }
    }

    // ───────────────────────── 杂项 ─────────────────────────

    private void copyMagnet(MagnetSource.Version v) {
        Toast.makeText(this, "正在取磁力…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            String m = null;
            try {
                m = MagnetSource.magnet(v.url);
            } catch (Throwable ignored) {}
            final String magnet = m;
            ui.post(() -> {
                if (magnet == null) {
                    Toast.makeText(this, "取不到磁力", Toast.LENGTH_SHORT).show();
                    return;
                }
                copyText(magnet);
                Toast.makeText(this, "磁力已复制", Toast.LENGTH_SHORT).show();
            });
        }, "copy").start();
    }

    private void copyText(String s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("大肥猪", s));
    }

    private void hideKeyboard() {
        InputMethodManager im = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (im != null) im.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private final class ItemAdapter extends BaseAdapter {
        @Override public int getCount() { return titles.size(); }
        @Override public Object getItem(int i) { return titles.get(i); }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View convert, ViewGroup parent) {
            LinearLayout row;
            TextView t1, t2;
            if (convert == null) {
                row = new LinearLayout(MagnetActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(Ui.dp(MagnetActivity.this, 14), Ui.dp(MagnetActivity.this, 12),
                        Ui.dp(MagnetActivity.this, 14), Ui.dp(MagnetActivity.this, 12));
                row.setBackground(Ui.round(MagnetActivity.this, Ui.CARD, 0x1FF1ECE2, 12));

                t1 = new TextView(MagnetActivity.this);
                t1.setTextColor(Ui.INK);
                t1.setTextSize(13);
                t1.setMaxLines(2);
                t1.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(t1);

                t2 = new TextView(MagnetActivity.this);
                t2.setTextColor(Ui.FAINT);
                t2.setTextSize(10.5f);
                LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                l2.topMargin = Ui.dp(MagnetActivity.this, 4);
                row.addView(t2, l2);

                LinearLayout wrap = new LinearLayout(MagnetActivity.this);
                wrap.setPadding(0, Ui.dp(MagnetActivity.this, 3), 0, Ui.dp(MagnetActivity.this, 3));
                wrap.addView(row, new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                wrap.setTag(new TextView[]{t1, t2});
                convert = wrap;
            }
            TextView[] texts = (TextView[]) convert.getTag();
            texts[0].setText(titles.get(position));
            texts[1].setText(subs.get(position));
            return convert;
        }
    }
}
