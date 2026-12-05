package com.wuwu.dafeizhu;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 贴边点击后弹出的「图标条」：只有图标、极窄的一竖条，点了在小窗里打开。
 * 条里放哪些图标由用户自己挑：长按拿掉，底部「＋」里勾选。
 */
public class PetLauncher {

    private static FrameLayout panelRoot;
    static Runnable onDismiss;
    private static long shownAt;              // 条关掉时通知桌宠（比如把小猪显回来）
    private static final Handler H = new Handler(Looper.getMainLooper());

    public static boolean showing() { return panelRoot != null; }

    /** 条是否还在（刚弹出来的 900ms 内算在，避免还没挂上就被当成掉了） */
    public static boolean attached() {
        if (panelRoot == null) return false;
        if (System.currentTimeMillis() - shownAt < 900) return true;
        return panelRoot.isAttachedToWindow();
    }

    public static void dismiss() {
        if (panelRoot == null) return;
        FrameLayout r = panelRoot;
        panelRoot = null;
        try {
            WindowManager wm = (WindowManager) r.getContext().getSystemService(Context.WINDOW_SERVICE);
            if (wm != null) wm.removeViewImmediate(r);
        } catch (Throwable ignored) { }
        Runnable cb = onDismiss;
        onDismiss = null;
        if (cb != null) { try { cb.run(); } catch (Throwable ignored) { } }
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    // ---------- 用户挑的图标集合 ----------

    /** 永远不出现在条里、也不出现在可挑选清单里的包（隐藏空间那些） */
    private static final String[] ALWAYS_BLOCK = { "com.vehicles.select" };

    private static List<String> blocked(Context c) {
        List<String> out = new ArrayList<>();
        for (String p : ALWAYS_BLOCK) out.add(p);
        String s = c.getSharedPreferences("dfz", 0).getString("app_block", "");
        if (s != null && !s.isEmpty()) for (String p : s.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    /** 把「已隐藏」里用户自己加的那些恢复显示（系统隐藏空间那几条不动） */
    private static void restoreHidden(Context c) {
        c.getSharedPreferences("dfz", 0).edit().putString("app_block", "").apply();
    }

    private static int userHiddenCount(Context c) {
        String s = c.getSharedPreferences("dfz", 0).getString("app_block", "");
        if (s == null || s.isEmpty()) return 0;
        int n = 0;
        for (String p : s.split(",")) if (!p.isEmpty()) n++;
        return n;
    }

    /** 从条里拿掉（还能从 ＋ 里加回来） */
    private static void hideApp(Context c, String pkg) {
        List<String> pins = pins(c);
        pins.remove(pkg);
        savePins(c, pins);
        List<String> b = new ArrayList<>();
        String s = c.getSharedPreferences("dfz", 0).getString("app_block", "");
        if (s != null && !s.isEmpty()) for (String p : s.split(",")) if (!p.isEmpty()) b.add(p);
        if (!b.contains(pkg)) b.add(pkg);
        StringBuilder sb = new StringBuilder();
        for (String p : b) { if (sb.length() > 0) sb.append(','); sb.append(p); }
        c.getSharedPreferences("dfz", 0).edit().putString("app_block", sb.toString()).apply();
    }

    private static List<String> pins(Context c) {
        List<String> out = new ArrayList<>();
        String s = c.getSharedPreferences("dfz", 0).getString("app_pins", "");
        if (s == null || s.isEmpty()) return out;
        for (String p : s.split(",")) if (!p.isEmpty()) out.add(p);
        return out;
    }

    private static void savePins(Context c, List<String> pins) {
        StringBuilder sb = new StringBuilder();
        for (String p : pins) { if (sb.length() > 0) sb.append(','); sb.append(p); }
        c.getSharedPreferences("dfz", 0).edit().putString("app_pins", sb.toString()).apply();
    }

    private static void togglePin(Context c, String pkg) {
        List<String> p = pins(c);
        if (p.contains(pkg)) p.remove(pkg); else p.add(pkg);
        savePins(c, p);
    }

    private static void remember(Context c, String pkg) {
        String cur = c.getSharedPreferences("dfz", 0).getString("app_recent", "");
        StringBuilder sb = new StringBuilder(pkg);
        int n = 0;
        for (String p : cur.split(",")) {
            if (p.isEmpty() || p.equals(pkg)) continue;
            if (n++ >= 8) break;
            sb.append(',').append(p);
        }
        c.getSharedPreferences("dfz", 0).edit().putString("app_recent", sb.toString()).apply();
    }

    // ---------- 应用列表 ----------

    private static List<ResolveInfo> allApps(Context c) {
        PackageManager pm = c.getPackageManager();
        Intent main = new Intent(Intent.ACTION_MAIN, null);
        main.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> all = pm.queryIntentActivities(main, 0);
        List<ResolveInfo> out = new ArrayList<>();
        String self = c.getPackageName();
        List<String> blocked = blocked(c);
        for (ResolveInfo r : all) {
            if (r.activityInfo == null) continue;
            if (self.equals(r.activityInfo.packageName)) continue;
            if (blocked.contains(r.activityInfo.packageName)) continue;
            out.add(r);
        }
        final PackageManager pm2 = pm;
        final String recent = c.getSharedPreferences("dfz", 0).getString("app_recent", "");
        Collections.sort(out, new Comparator<ResolveInfo>() {
            @Override public int compare(ResolveInfo a, ResolveInfo b) {
                int ra = rank(recent, a.activityInfo.packageName);
                int rb = rank(recent, b.activityInfo.packageName);
                if (ra != rb) return ra - rb;
                return String.valueOf(a.loadLabel(pm2)).compareTo(String.valueOf(b.loadLabel(pm2)));
            }
        });
        return out;
    }

    private static int rank(String recent, String pkg) {
        if (recent == null || recent.isEmpty()) return 99;
        String[] arr = recent.split(",");
        for (int i = 0; i < arr.length; i++) if (arr[i].equals(pkg)) return i;
        return 99;
    }

    private static ResolveInfo resolve(Context c, String pkg) {
        for (ResolveInfo r : allApps(c)) if (pkg.equals(r.activityInfo.packageName)) return r;
        return null;
    }

    // ---------- 极窄图标条 ----------

    /** 最多这么高：正好 5 个图标，再多就在条里往下滑 */
    private static int stripMaxH(Context c, int rows, boolean compact) {
        return dp(c, compact ? 34 : 44) * rows + dp(c, compact ? 30 : 38) + dp(c, 18);
    }

    /** 贴边弹条：条贴在屏幕边（side="L"/"R"）。 */
    public static void show(Context ctx, String side, int anchorY) {
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int w = dp(ctx, 46);
        int left = "R".equals(side) ? screenW - w - dp(ctx, 4) : dp(ctx, 4);
        showAt(ctx, left, anchorY, side, 5, false);
    }

    public static void showAt(Context ctx, int leftPx, int anchorY, String side) {
        showAt(ctx, leftPx, anchorY, side, 5, false);
    }

    public static void showAt(Context ctx, int leftPx, int anchorY, String side, int maxRows) {
        showAt(ctx, leftPx, anchorY, side, maxRows, false);
    }

    /** 在指定横坐标弹条：小猪抱着它的时候用，条的中间对准指定位置。 */
    public static void showAt(Context ctx, int leftPx, int anchorY, String side, int maxRows, boolean compact) {
        build(ctx, leftPx, anchorY, side, maxRows, compact, false);
    }

    /** 条从 topY 开始往下展开（抱在猪身上时用，不挡脸）。 */
    public static void showBelow(Context ctx, int leftPx, int topY, String side, int maxRows, boolean compact) {
        build(ctx, leftPx, topY, side, maxRows, compact, true);
    }

    private static void build(Context ctx, int leftPx, int anchorY, String side, int maxRows, boolean compact, boolean fromTop) {
        dismiss();
        final Context c = ctx;
        final WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        final String sd = side;
        final int ay = anchorY;
        final int left = leftPx;
        final int rows = maxRows;
        final boolean cmp = compact;
        final boolean ft = fromTop;
        final int cellH = dp(c, compact ? 34 : 44);
        final int iconSz = dp(c, compact ? 28 : 35);

        int screenW = c.getResources().getDisplayMetrics().widthPixels;

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(Color.TRANSPARENT);
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(c, 24));
        bg.setStroke(dp(c, 1), 0x149C8E86);
        card.setBackground(bg);
        card.setPadding(dp(c, 5), dp(c, 8), dp(c, 5), dp(c, 8));
        card.setElevation(dp(c, 8));

        List<String> pin = pins(c);
        List<ResolveInfo> list = new ArrayList<>();
        if (pin.isEmpty()) {                       // 还没挑过就先给前 9 个，挑过之后只显示挑的
            list.addAll(allApps(c));
            if (list.size() > 9) list = new ArrayList<>(list.subList(0, 9));
        } else {
            for (String p : pin) {
                ResolveInfo r = resolve(c, p);
                if (r != null) list.add(r);
            }
        }

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final List<ResolveInfo> shown = list;
        for (final ResolveInfo ri : shown) {
            final String pkg = ri.activityInfo.packageName;
            FrameLayout cell = new FrameLayout(c);
            GradientDrawable cb = new GradientDrawable();
            cb.setColor(0x00000000);
            cb.setCornerRadius(dp(c, 14));
            cell.setBackground(cb);

            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            try { iv.setImageDrawable(ri.activityInfo.loadIcon(c.getPackageManager())); }
            catch (Throwable ignored) { }
            FrameLayout.LayoutParams ilp = new FrameLayout.LayoutParams(iconSz, iconSz);
            ilp.gravity = Gravity.CENTER;
            cell.addView(iv, ilp);

            cell.setOnClickListener(v -> {
                dismiss();
                remember(c, pkg);
                openInWindow(c, pkg, sd);
            });
            cell.setOnLongClickListener(v -> {          // 长按＝只从小条里拿掉，随时能加回来
                List<String> keep = new ArrayList<>();
                for (ResolveInfo x : shown)
                    if (!x.activityInfo.packageName.equals(pkg)) keep.add(x.activityInfo.packageName);
                savePins(c, keep);
                try {
                    android.widget.Toast.makeText(c, "已移出小条，＋ 里可以加回来",
                            android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) { }
                dismiss();
                H.postDelayed(() -> build(c, left, ay, sd, rows, cmp, ft), 110);
                return true;
            });
            col.addView(cell, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, cellH));
        }

        TextView plus = new TextView(c);
        plus.setText("＋");
        plus.setTextSize(compact ? 15f : 17f);
        plus.setGravity(Gravity.CENTER);
        plus.setTextColor(0xFFB08E86);
        plus.setOnClickListener(v -> showPicker(c, sd, ay, left, rows, cmp, ft));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(c, compact ? 30 : 38));
        plp.topMargin = dp(c, 2);
        card.addView(plus, plp);

        int panelW = dp(c, compact ? 42 : 46);
        int need = shown.size() * cellH + dp(c, compact ? 30 : 38) + dp(c, 18);
        int panelH = Math.min(stripMaxH(c, rows, cmp), Math.max(dp(c, 96), need));
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(panelW, panelH);
        wlp.gravity = Gravity.TOP | Gravity.START;
        wlp.leftMargin = Math.max(0, Math.min(screenW - panelW, left));
        wlp.topMargin = Math.max(dp(c, 54), Math.min(c.getResources().getDisplayMetrics().heightPixels
                - dp(c, 108) - panelH, ft ? ay : ay - panelH / 2));
        root.addView(card, wlp);

        root.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                float x = e.getX(), y = e.getY();
                boolean in = x >= card.getLeft() - dp(c, 6) && x <= card.getRight() + dp(c, 6)
                        && y >= card.getTop() - dp(c, 6) && y <= card.getBottom() + dp(c, 6);
                if (!in) { dismiss(); return true; }
            }
            return false;
        });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                PetService.overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try { wm.addView(root, lp); } catch (Throwable t) {
            lp.type = PetService.fallbackType();
            try { wm.addView(root, lp); } catch (Throwable t2) {
                android.util.Log.e("petbar", "addView fail", t2);
                return;
            }
        }
        panelRoot = root;
        shownAt = System.currentTimeMillis();

        card.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
    }


    // ---------- 挑图标的清单 ----------

    private static void showPicker(Context ctx, String side, int anchorY, int leftPx, int rows, boolean compact, boolean fromTop) {
        dismiss();
        final Context c = ctx;
        final WindowManager wm = (WindowManager) c.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return;
        final String sd = side;
        final int ay = anchorY;
        final int left = leftPx;
        final int rws = rows;
        final boolean cmp = compact;
        final boolean ft = fromTop;

        int screenW = c.getResources().getDisplayMetrics().widthPixels;
        int screenH = c.getResources().getDisplayMetrics().heightPixels;

        FrameLayout root = new FrameLayout(c);
        root.setBackgroundColor(0x33000000);
        if (Build.VERSION.SDK_INT >= 29) root.setForceDarkAllowed(false);

        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFFFFFFFF);
        bg.setCornerRadius(dp(c, 26));
        bg.setStroke(dp(c, 1), 0x149C8E86);
        card.setBackground(bg);
        card.setPadding(dp(c, 6), dp(c, 12), dp(c, 6), dp(c, 6));
        card.setElevation(dp(c, 10));

        TextView title = new TextView(c);
        title.setText("挑要放进小条的图标");
        title.setTextSize(12f);
        title.setTextColor(0xFF9C8E86);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, dp(c, 8));
        card.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ScrollView sv = new ScrollView(c);
        sv.setVerticalScrollBarEnabled(false);
        card.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        sv.addView(col, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        List<String> pin = pins(c);
        for (final ResolveInfo ri : allApps(c)) {
            final String pkg = ri.activityInfo.packageName;
            LinearLayout row = new LinearLayout(c);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(c, 8), dp(c, 5), dp(c, 10), dp(c, 5));

            ImageView iv = new ImageView(c);
            iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
            try { iv.setImageDrawable(ri.activityInfo.loadIcon(c.getPackageManager())); }
            catch (Throwable ignored) { }
            row.addView(iv, new LinearLayout.LayoutParams(dp(c, 30), dp(c, 30)));

            TextView tv = new TextView(c);
            try { tv.setText(ri.loadLabel(c.getPackageManager())); }
            catch (Throwable ignored) { tv.setText(pkg); }
            tv.setTextSize(12.5f);
            tv.setTextColor(0xFF4A3F3A);
            tv.setSingleLine(true);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            tlp.leftMargin = dp(c, 9);
            row.addView(tv, tlp);

            final TextView mark = new TextView(c);
            mark.setTextSize(15f);
            mark.setGravity(Gravity.CENTER);
            boolean on = pin.contains(pkg);
            mark.setText(on ? "✓" : "＋");
            mark.setTextColor(on ? 0xFFE48C9A : 0xFFCFC6C2);
            row.addView(mark, new LinearLayout.LayoutParams(dp(c, 26), dp(c, 26)));

            row.setOnClickListener(v -> {              // 点一下＝加进小条／拿出去
                togglePin(c, pkg);
                boolean nowOn = pins(c).contains(pkg);
                mark.setText(nowOn ? "✓" : "＋");
                mark.setTextColor(nowOn ? 0xFFE48C9A : 0xFFCFC6C2);
            });
            row.setOnLongClickListener(v -> {          // 长按＝隐藏空间，先不显示（底部可恢复）
                hideApp(c, pkg);
                try {
                    android.widget.Toast.makeText(c, "已收进隐藏，底部可恢复",
                            android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) { }
                dismiss();
                H.postDelayed(() -> showPicker(c, sd, ay, left, rws, cmp, ft), 110);
                return true;
            });
            col.addView(row, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 46)));
        }

        int hidN = userHiddenCount(c);
        if (hidN > 0) {
            TextView back = new TextView(c);
            back.setText("恢复隐藏的 " + hidN + " 个应用");
            back.setTextSize(12f);
            back.setGravity(Gravity.CENTER);
            back.setTextColor(0xFF9C8E86);
            back.setOnClickListener(v -> {
                restoreHidden(c);
                dismiss();
                H.postDelayed(() -> showPicker(c, sd, ay, left, rws, cmp, ft), 110);
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 36));
            blp.topMargin = dp(c, 6);
            card.addView(back, blp);
        }

        TextView done = new TextView(c);
        done.setText("完成");
        done.setTextSize(13f);
        done.setGravity(Gravity.CENTER);
        done.setTextColor(0xFFE48C9A);
        GradientDrawable db = new GradientDrawable();
        db.setColor(0x14E48C9A);
        db.setCornerRadius(dp(c, 18));
        done.setBackground(db);
        done.setOnClickListener(v -> {
            dismiss();
            H.postDelayed(() -> build(c, left, ay, sd, rws, cmp, ft), 110);
        });
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(c, 42));
        dlp.topMargin = dp(c, 8);
        dlp.leftMargin = dp(c, 6);
        dlp.rightMargin = dp(c, 6);
        card.addView(done, dlp);

        int cardW = Math.min(Math.round(screenW * 0.56f), dp(c, 226));
        int cardH = Math.min(Math.round(screenH * 0.64f), dp(c, 500));
        FrameLayout.LayoutParams wlp = new FrameLayout.LayoutParams(cardW, cardH);
        wlp.gravity = Gravity.CENTER;
        root.addView(card, wlp);

        root.setOnTouchListener((v, e) -> {
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                float x = e.getX(), y = e.getY();
                boolean in = x >= card.getLeft() && x <= card.getRight()
                        && y >= card.getTop() && y <= card.getBottom();
                if (!in) {                             // 点外面＝回到小条
                    dismiss();
                    H.postDelayed(() -> build(c, left, ay, sd, rows, cmp, ft), 110);
                    return true;
                }
            }
            return false;
        });

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
                PetService.overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        if (Build.VERSION.SDK_INT >= 28) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        }
        try { wm.addView(root, lp); } catch (Throwable t) {
            lp.type = PetService.fallbackType();
            try { wm.addView(root, lp); } catch (Throwable t2) {
                android.util.Log.e("petbar", "addView fail", t2);
                return;
            }
        }
        panelRoot = root;
        shownAt = System.currentTimeMillis();

        card.setAlpha(0f);
        card.setScaleX(0.94f);
        card.setScaleY(0.94f);
        card.animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(160).setInterpolator(new DecelerateInterpolator()).start();
    }

    // ---------- 开小窗 ----------

    /** 用小窗（freeform）打开指定包；不支持就退回普通全屏启动。 */
    public static boolean openInWindow(Context c, String pkg, String side) {
        PackageManager pm = c.getPackageManager();
        Intent it = pm.getLaunchIntentForPackage(pkg);
        if (it == null) return false;
        it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        int screenW = c.getResources().getDisplayMetrics().widthPixels;
        int screenH = c.getResources().getDisplayMetrics().heightPixels;
        int w = Math.round(screenW * 0.78f);
        int h = Math.round(screenH * 0.60f);
        int left = "R".equals(side) ? dp(c, 6) : screenW - w - dp(c, 6);
        int top = Math.max(dp(c, 64), Math.round(screenH * 0.13f));
        try {
            if (Build.VERSION.SDK_INT >= 24) {
                android.app.ActivityOptions o = android.app.ActivityOptions.makeBasic();
                try {
                    java.lang.reflect.Method m = android.app.ActivityOptions.class
                            .getMethod("setLaunchWindowingMode", int.class);
                    m.invoke(o, 5);                     // FREEFORM
                } catch (Throwable ignored) { }
                o.setLaunchBounds(new Rect(left, top, left + w, top + h));
                c.startActivity(it, o.toBundle());
                return true;
            }
        } catch (Throwable ignored) { }
        try { c.startActivity(it); return true; } catch (Throwable ignored) { }
        return false;
    }
}
