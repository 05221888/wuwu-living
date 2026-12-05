package com.wuwu.dafeizhu;

import android.app.Activity;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.util.Log;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;

/**
 * 原生全屏播放器。
 *
 * 存在的理由只有一个：本机 WebView 是 Chrome 83，解不了 HEVC，而红果只给 HEVC。
 * 网页那边识别到 hevc 就把本机流（127.0.0.1 上已解密的 mp4）丢过来，这里用 MediaPlayer
 * 硬件解码播，画面声音都正常；换集再回头喊网页的 playEpisode，状态只保留网页那一份。
 *
 * 采集站的 m3u8 仍然走网页的 hls.js，不进这里（这里放不了 m3u8）。
 */
public class VideoActivity extends Activity {

    private VideoView video;
    private TextView tip, titleView, epView;
    private int vw, vh;
    private boolean rotated = false;      // 用户手动转过屏，之后不再按画面方向自动转
    private int index = 0, total = 0;
    private boolean hongguo = false;

    /** 倍速 / 手势 */
    private MediaPlayer mp = null;
    private float rate = 1f;
    private TextView rateBtn = null;
    private LinearLayout ratePanel = null;
    private TextView rateLabel = null;
    private android.widget.SeekBar rateBar = null;
    private TextView hint = null;
    private MediaController controller = null;
    private final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

    // 手势状态：0 无 / 1 横滑找进度 / 2 竖滑音量 / 3 竖滑亮度 / 4 长按加速
    private int gMode = 0;
    private float gx = 0, gy = 0, gBright = 0.5f;
    private long gT0 = 0, lastTap = 0;
    private int gStartPos = 0, gStartVol = 0, gPreview = 0;
    private float rateBeforeHold = 1f;
    private boolean gSkip = false;   // 手指落在倍速条上时，别当成滑动手势

    /** 网页预取好的下一集：播完直接接上，不闪回网页再重开播放器。 */
    private String nextUrl = null;
    private boolean pendingNext = false;      // 点了下一集、地址还没到，先别关播放器
    private boolean pendingSkip = false;      // 点了「不感兴趣」，等下一部备好就自动翻过去
    private String prevUrl = null;
    private String prevSub = "";
    private boolean pendingPrev = false;
    private LinearLayout headBox = null, barBox = null;
    /** 竖屏播放页（红果式刷剧进来的）：视频在上、信息在下的竖屏壳子 */
    private boolean portrait = false;
    private LinearLayout pPanel = null, pRow = null;
    private TextView pTitle = null, pEp = null, pBlurb = null, fFavBtn = null;

    /* ── 刷剧新版式：顶栏 / 右侧动作栏 / 底部信息与整剧入口 / 常显细进度条 ── */
    private LinearLayout fbTop = null, fbRail = null, fbBottom = null, fbTags = null, fbEntry = null, fbFoot = null;
    private TextView fbStarIcon = null, fbStarLabel = null, fbEpChip = null, fbSumChip = null;
    private TextView fbEntryText = null, fbExpand = null, fbRateIcon = null, fbRateLabel = null;
    private View fbMenu = null, fbClose = null, fbFull = null, fbTitleRow = null;
    private Bar fbBar = null;
    /* ── 刷剧：红果式全屏竖滑换剧（一屏一部，真在放视频） ── */
    private boolean feedMode = false;
    private String feedId = "", feedUrl = "";
    private String feedNextUrl = null, feedNextTitle = "", feedNextBlurb = "", feedNextId = "";
    private int feedNextTotal = 0;
    private final java.util.ArrayList<String[]> feedHist = new java.util.ArrayList<>();
    private static float LAST_RATE = 1f;      // 换播放器实例（上一集/下一集全新开）也要记住倍速
    private String nextSub = "";
    private boolean prefetchFired = false;
    private Uri curUri = null;        // 当前这条流，出错重试用
    private int errCount = 0;         // 本集连续出错次数，重试两次还不行就认
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());

    /** 当前这一个播放器实例：网页要把「下一集地址」塞进来，只能找到它。 */
    private static java.lang.ref.WeakReference<VideoActivity> CUR = null;

    static void pushNext(final String url, final int idx, final int all, final String sub) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.setNext(url, idx, all, sub); }
        });
    }

    private void setNext(String url, int idx, int all, String sub) {
        // 只认「下一集」那一条，别的（网页算错了/已经跳过去）一律忽略
        plog("setNext idx=" + idx + " all=" + all + " sub=" + sub);
        if (this.index + 1 != idx) return;
        this.nextUrl = url;
        this.nextSub = sub == null ? "" : sub;
        if (all > 0) this.total = all;
        if (pendingNext) {           // 用户正等着看下一集，来地址了马上接
            pendingNext = false;
            advanceInline();
        }
    }

    /** 播到剩 30 秒就让网页去备下一集；整集不到 30 秒就一开始就备。 */
    private final Runnable tick = new Runnable() {
        public void run() {
            try {
                if (!feedMode && video != null && video.isPlaying()) {
                    int d = video.getDuration();
                    int p = video.getCurrentPosition();
                    // 短集（≤2 分钟）一开播就把下两集备好；长片留到剩 2 分钟再备
                    int thr = (d > 0 && d <= 120000) ? d : 120000;
                    if (d > 0 && !prefetchFired && (d - p) <= thr) {
                        prefetchFired = true;
                        RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
                    }
                }
                // 顶上的剧名/集数/下一集/倍速跟着进度条的显隐一起走
                boolean cshow = controller != null && controller.isShowing();
                int vis = cshow ? View.VISIBLE : View.GONE;
                if (!portrait) {   // 竖屏壳子里顶栏不参与（信息在下面那块）
                    if (headBox != null && headBox.getVisibility() != vis) headBox.setVisibility(vis);
                    if (barBox != null && barBox.getVisibility() != vis) barBox.setVisibility(vis);
                }
                // 刷剧底部那条细进度条一直跟着播，不用点屏幕也能看到进度
                if (feedMode && fbBar != null && video != null) {
                    int d = video.getDuration();
                    int p = video.getCurrentPosition();
                    fbBar.setP(d > 0 ? (float) p / d : 0f);
                }
                // 竖屏/刷剧里没有系统控制条，倍速面板得让它自己待着，别 400ms 就被收掉
                if (!cshow && !portrait && ratePanel != null && ratePanel.getVisibility() == View.VISIBLE) {
                    ratePanel.setVisibility(View.GONE);
                }
            } catch (Throwable ignored) { }
            hideBars();
            ticker.postDelayed(this, 400);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideBars();
        // 别让下面的网页被系统冻住：刷剧要一直备下一集，详情页也要能接着划
        RoomWebActivity.thaw();
        ui.postDelayed(new Runnable() {
            public void run() {
                RoomWebActivity.thaw();
                if (!isFinishing()) ui.postDelayed(this, 2000);
            }
        }, 1500);

        String path = getIntent().getStringExtra("path");
        String uriStr = getIntent().getStringExtra("uri");
        String remote = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");
        String ep = getIntent().getStringExtra("ep");
        String sub = getIntent().getStringExtra("sub");
        String blurbIn = getIntent().getStringExtra("blurb");
        index = getIntent().getIntExtra("index", 0);
        total = getIntent().getIntExtra("total", 0);
        hongguo = getIntent().getBooleanExtra("hongguo", false);
        portrait = getIntent().getBooleanExtra("portrait", false);
        feedMode = getIntent().getBooleanExtra("feed", false);
        if (feedMode) { portrait = true; feedUrl = remote == null ? "" : remote; feedId = getIntent().getStringExtra("fid") == null ? "" : getIntent().getStringExtra("fid"); }
        if (portrait) {
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            rotated = true;   // 别让 onPrepared 按画面比例又转回横屏
        }

        // 看片时先把桌宠收起来，回来再放出来（它浮在所有窗口上面，会挡画面）
        if (hongguo) PetService.setHidden(true);
        CUR = new java.lang.ref.WeakReference<VideoActivity>(this);
        ticker.postDelayed(tick, 1200);
        // 网页可能在本页起来之前就把「下一集」备好了（那时找不到人，白送），
        // 这里喊它把缓存再送一遍，免得点下一集还要干等。
        ui.postDelayed(new Runnable() {
            public void run() {
                if (hongguo && !feedMode) RoomWebActivity.js("window.__vodRepushNext&&window.__vodRepushNext(" + index + ")");
            }
        }, 600);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF000000);

        video = new VideoView(this);
        FrameLayout.LayoutParams vLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vLp.gravity = Gravity.CENTER;
        root.addView(video, vLp);

        tip = new TextView(this);
        tip.setTextColor(0xFFEFE9DF);
        tip.setTextSize(13);
        tip.setGravity(Gravity.CENTER);
        tip.setVisibility(View.GONE);
        root.addView(tip, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 顶部：剧名 + 集数（压在画面左上角）
        LinearLayout head = new LinearLayout(this);
        headBox = head;
        head.setOrientation(LinearLayout.VERTICAL);
        titleView = new TextView(this);
        titleView.setText(title == null ? "" : title);
        titleView.setTextColor(0xFFEFE9DF);
        titleView.setTextSize(13);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setShadowLayer(8, 0, 1, 0xCC000000);
        head.addView(titleView);

        epView = new TextView(this);
        epView.setText("");
        updateEpLabel();
        epView.setTextColor(0xCCEFE9DF);
        epView.setTextSize(11.5f);
        epView.setSingleLine(true);
        epView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        epView.setShadowLayer(8, 0, 1, 0xCC000000);
        epView.setPadding(0, Ui.dp(this, 3), 0, 0);
        head.addView(epView);
        FrameLayout.LayoutParams hLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.gravity = Gravity.TOP | Gravity.START;
        hLp.topMargin = Ui.dp(this, 16) + statusBarH();
        hLp.leftMargin = Ui.dp(this, 16);
        hLp.rightMargin = Ui.dp(this, 165);
        root.addView(head, hLp);

        // 右上：上一集 / 下一集 / 横竖 / 关闭
        LinearLayout bar = new LinearLayout(this);
        barBox = bar;
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);


        FrameLayout.LayoutParams bLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.gravity = Gravity.TOP | Gravity.END;
        bLp.topMargin = Ui.dp(this, 12) + statusBarH();
        bLp.rightMargin = Ui.dp(this, 12);
        root.addView(bar, bLp);
        refreshBar();

        // 手势提示浮层（拖动进度 / 音量 / 亮度 / 长按加速都在这上面显示）
        hint = new TextView(this);
        hint.setTextColor(0xFFFFFFFF);
        hint.setTextSize(13.5f);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0xB3000000);
        hb.setCornerRadius(Ui.dp(this, 12));
        hint.setBackground(hb);
        hint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.CENTER;
        root.addView(hint, hlp);

        // 倍速条：点「1×」弹出来，自己拖动，0.5× ~ 5×
        ratePanel = new LinearLayout(this);
        ratePanel.setOrientation(LinearLayout.VERTICAL);
        ratePanel.setVisibility(View.GONE);
        GradientDrawable pb = new GradientDrawable();
        pb.setColor(0xCC111111);
        pb.setCornerRadius(Ui.dp(this, 14));
        pb.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        ratePanel.setBackground(pb);
        ratePanel.setPadding(Ui.dp(this, 12), Ui.dp(this, 8), Ui.dp(this, 12), Ui.dp(this, 4));

        rateLabel = new TextView(this);
        rateLabel.setText("倍速 " + fmtRate(1f));
        rateLabel.setTextColor(0xFFEFE9DF);
        rateLabel.setTextSize(12f);
        ratePanel.addView(rateLabel);

        rateBar = new android.widget.SeekBar(this);
        rateBar.setMax(18);           // 0.5 + 18*0.25 = 5.0
        rateBar.setProgress(2);       // 1.0×
        rate = LAST_RATE;             // 上一次调到几倍，这次接着用
        rateBar.setThumbTintList(android.content.res.ColorStateList.valueOf(0xFFFF7A45));
        rateBar.setProgressTintList(android.content.res.ColorStateList.valueOf(0xFFFF7A45));
        rateBar.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(0x40FFFFFF));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Ui.dp(this, 208),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 2);
        rateBar.setLayoutParams(slp);
        rateBar.setOnSeekBarChangeListener(new android.widget.SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(android.widget.SeekBar sb, int p, boolean fromUser) {
                float r = 0.5f + p * 0.25f;
                if (fromUser) setRate(r);
                rateLabel.setText("倍速 " + fmtRate(r));
            }
            public void onStartTrackingTouch(android.widget.SeekBar sb) { }
            public void onStopTrackingTouch(android.widget.SeekBar sb) { }
        });
        ratePanel.addView(rateBar);

        FrameLayout.LayoutParams rLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.gravity = Gravity.TOP | Gravity.END;
        rLp.topMargin = Ui.dp(this, 48) + statusBarH();
        rLp.rightMargin = Ui.dp(this, 12);
        root.addView(ratePanel, rLp);

        if (feedMode) {
            // 刷剧：照红果/抖音那种单列版式搭（顶栏 + 中间视频 + 右侧动作栏 + 底部信息 + 整剧入口）
            buildFeedUi(root, title, blurbIn);
        } else {
            // ── 竖屏播放块：视频占上半屏，下面剧名/集数/按钮
            pPanel = new LinearLayout(this);
            pPanel.setOrientation(LinearLayout.VERTICAL);
            pPanel.setPadding(Ui.dp(this, 22), 0, Ui.dp(this, 22), 0);
            pPanel.setVisibility(portrait ? View.VISIBLE : View.GONE);

            pTitle = new TextView(this);
            pTitle.setText(title == null ? "" : title);
            pTitle.setTextColor(0xFFF6F1E7);
            pTitle.setTextSize(18f);
            pTitle.setSingleLine(true);
            pTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
            pPanel.addView(pTitle);

            pEp = new TextView(this);
            pEp.setTextColor(0xFFFFD9A8);
            pEp.setTextSize(12.5f);
            LinearLayout.LayoutParams pelp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pelp.topMargin = Ui.dp(this, 7);
            pPanel.addView(pEp, pelp);

            pBlurb = new TextView(this);
            pBlurb.setTextColor(0xB3F2ECE2);
            pBlurb.setTextSize(12.5f);
            pBlurb.setLineSpacing(Ui.dp(this, 2), 1f);
            pBlurb.setText(blurbIn == null ? "" : blurbIn);
            pBlurb.setMaxLines(2);
            pBlurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pblp.topMargin = Ui.dp(this, 8);
            pPanel.addView(pBlurb, pblp);
            pBlurb.setVisibility(View.GONE);

            pRow = new LinearLayout(this);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            LinearLayout.LayoutParams prlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            prlp.topMargin = Ui.dp(this, 16);
            pPanel.addView(pRow, prlp);

            FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.gravity = Gravity.BOTTOM;
            pLp.bottomMargin = Ui.dp(this, 30);
            root.addView(pPanel, pLp);
        }

        if (portrait) {           // 竖屏壳子不要那两排横屏按钮，信息都搬到下面那块了
            headBox.setVisibility(View.GONE);
            barBox.setVisibility(View.GONE);
        }

        setContentView(root);
        refreshPortrait();

        controller = new MediaController(this);
        controller.setAnchorView(video);
        video.setMediaController(controller);

        video.setOnPreparedListener(player -> {
            mp = player;
            player.setLooping(false);
            vw = player.getVideoWidth();
            vh = player.getVideoHeight();
            try { player.setVideoScalingMode(android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT); } catch (Exception ignored) { }
            // 横屏剧自动横过来，竖屏短剧保持竖屏（用户手动转过就不再干预）
            if (!rotated && !portrait && vw > 0 && vh > 0) {
                boolean landNow = getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
                if (vw > vh && !landNow) {
                    setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                } else if (vw < vh && landNow) {
                    setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                }
            }
            fit();
            errCount = 0;
            video.start();
            if (rate != 1f) setRate(rate);   // 换集后倍速要跟过来
            // 进度条默认静默：起播/换集都不主动弹，只有用户单击才叫出来
            ui.postDelayed(() -> {
                try { if (controller != null) controller.hide(); } catch (Throwable ignored) { }
            }, 700);
        });
        video.setOnCompletionListener(player -> {
            plog("completion");
            if (feedMode) { goNextFeed(); return; }
            if (hongguo && nextUrl != null) {
                advanceInline();
                return;
            }
            if (hongguo && index + 1 < total) {
                goNext();   // 没预取到就退回「让网页重开」的老路
                return;
            }
            Toast.makeText(this, "放完了", Toast.LENGTH_SHORT).show();
            finish();
        });
        video.setOnErrorListener((player, what, extra) -> {
            plog("error " + what + "/" + extra);
            // 系统解码器偶发自己挂掉（logcat 里是 media.extractor died / error 100,1），
            // 同一个文件重开一次基本就好。红果集更不该丢给系统播放器：用户要的是
            // 直接接着看，不是「用哪个播放器」的对话框。
            if (errCount < 2 && curUri != null) {
                errCount++;
                ui.postDelayed(new Runnable() {
                    public void run() {
                        try {
                            video.setVideoURI(curUri);
                            video.start();
                        } catch (Throwable ignored) { }
                    }
                }, 900);
                return true;
            }
            if (hongguo) {
                Toast.makeText(this, "这集播不了，回去点重载试试", Toast.LENGTH_SHORT).show();
                finish();
                return true;
            }
            if (remote != null && !remote.isEmpty()) {
                tip.setText("本机播放器打不开这条流\n正在交给系统播放器");
                tip.setVisibility(View.VISIBLE);
                openExternal(remote);
                return true;
            }
            tip.setText("这个视频放不了\n可能是编码不支持，换一个格式试试");
            tip.setVisibility(View.VISIBLE);
            return true;
        });

        showRateSelected();

        try {
            Uri u = null;
            if (remote != null && !remote.isEmpty()) u = Uri.parse(remote);
            else if (uriStr != null && !uriStr.isEmpty()) u = Uri.parse(uriStr);
            else if (path != null) u = Uri.fromFile(new File(path));
            if (u == null) {
                Toast.makeText(this, "找不到文件", Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            curUri = u;
            video.setVideoURI(u);
            video.requestFocus();
        } catch (Exception e) {
            tip.setText("打不开这个视频");
            tip.setVisibility(View.VISIBLE);
        }
    }

    /** 接着播下一集：同一个播放器里换源，页面只同步页码。 */
    private void advanceInline() {
        String u = nextUrl;
        String sub = nextSub;
        nextUrl = null;
        nextSub = "";
        prefetchFired = false;
        plog("advanceInline start");
        final boolean wasShowing = controller != null && controller.isShowing();
        index = index + 1;
        prevUrl = null; prevSub = "";
        updateEpLabel();
        refreshBar();
        try {
            curUri = Uri.parse(u);
            errCount = 0;
            video.setVideoURI(curUri);
            video.start();
        } catch (Throwable e) {
            RoomWebActivity.js("window.__vodNext&&window.__vodNext()");
            finish();
            return;
        }
        // 页码同步回网页（它会按新页码去备再下一集）
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        warmPrev();
        quietController(wasShowing);
        hideHintSoon();          // 「正在准备下一集」这类提示，换好了就收
    }

    /** 换集时 VideoView 会自己把进度条顶出来；换完一律按回去，别弹。 */
    private void quietController(final boolean wasShowing) {
        Runnable hide = new Runnable() {
            public void run() {
                try { if (controller != null) controller.hide(); } catch (Throwable ignored) { }
            }
        };
        ui.postDelayed(hide, 260);
        ui.postDelayed(hide, 900);
    }

    /** 下一集：地址已经备好就原地换，画面不闪；没备好就让网页现取，取到再原地换。 */
    private void goNext() {
        // 刷剧（发现）模式：一屏一部，上滑直接换下一部的第 1 集；
        // 想追某部剧的后续集，点「详情」进剧集页再播，那边才是上滑换集。
        if (feedMode) { goNextFeed(); return; }
        plog("goNext");
        if (!hongguo) { finish(); return; }
        if (nextUrl != null) { advanceInline(); return; }
        if (pendingNext) return;
        pendingNext = true;
        RoomWebActivity.js("window.__vodNeedNext&&window.__vodNeedNext(" + (index + 1) + ")");
        // 万一网页那边取不到（源挂了），10 秒后退回老路：关掉自己让网页重开
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!pendingNext) return;
                pendingNext = false;
                RoomWebActivity.js("window.__vodNext&&window.__vodNext()");
                finish();
            }
        }, 10000);
    }

    /** 上一集：同样原地换，不闪回网页。 */
    private void goPrev() {
        // 刷剧（发现）模式：下滑回上一部（第 1 集）
        if (feedMode) { goPrevFeed(); return; }
        plog("goPrev");
        if (!hongguo) { finish(); return; }
        if (prevUrl != null) { inlinePrev(); return; }
        if (pendingPrev) return;
        pendingPrev = true;
        RoomWebActivity.js("window.__vodNeedPrev&&window.__vodNeedPrev(" + (index - 1) + ")");
        ui.postDelayed(new Runnable() {
            public void run() {
                if (!pendingPrev) return;
                pendingPrev = false;
                RoomWebActivity.js("window.__vodPrev&&window.__vodPrev()");
                finish();
            }
        }, 10000);
    }

    private void inlinePrev() {
        String u = prevUrl;
        String sub = prevSub;
        prevUrl = null; prevSub = "";
        if (u == null || index <= 0) { finish(); return; }
        plog("inlinePrev start");
        final boolean wasShowing = controller != null && controller.isShowing();
        prefetchFired = false;
        index = index - 1;
        nextUrl = null; nextSub = "";
        updateEpLabel();
        refreshBar();
        try {
            curUri = Uri.parse(u);
            errCount = 0;
            video.setVideoURI(curUri);
            video.start();
        } catch (Throwable e) {
            RoomWebActivity.js("window.__vodPrev&&window.__vodPrev()");
            finish();
            return;
        }
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        warmPrev();
        quietController(wasShowing);
        hideHintSoon();
    }

    static void pushPrev(final String url, final int idx, final int all, final String sub) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.setPrev(url, idx, all, sub); }
        });
    }

    private void setPrev(String url, int idx, int all, String sub) {
        plog("setPrev idx=" + idx + " sub=" + sub);
        if (this.index - 1 != idx) return;
        this.prevUrl = url;
        this.prevSub = sub == null ? "" : sub;
        if (pendingPrev) {
            pendingPrev = false;
            inlinePrev();
        }
    }

    /** 顶部按钮随时重建：原地跳到第 N 集后，「上一集」该出现就得出现。 */
    private void refreshBar() {
        if (barBox == null) return;
        plog("refreshBar");
        updateEpLabel();
        barBox.removeAllViews();
        if (hongguo && total > 0) {
            if (index > 0) barBox.addView(pill("上一集", v -> goPrev()));
            if (index + 1 < total) barBox.addView(pill("下一集", v -> goNext()));
        }
        barBox.addView(pill("横竖", v -> {
            rotated = true;
            boolean land = getResources().getConfiguration().orientation
                    == Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(land
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        }));
        rateBtn = pill(fmtRate(rate), v -> toggleRatePanel());
        barBox.addView(rateBtn);
        barBox.addView(pill("关闭", v -> finish()));
        refreshPortrait();
    }

    /** 竖屏那块：剧名/集数/上一集/下一集/横屏观看/倍速/关闭 */
    private void refreshPortrait() {
        if (feedMode) { refreshFeedMeta(); return; }   // 刷剧走另一套版式
        if (pRow == null) return;
        pRow.removeAllViews();
        if (hongguo && total > 0) {
            if (index > 0) pRow.addView(pill("上一集", v -> goPrev()));
            if (index + 1 < total) pRow.addView(pill("下一集", v -> goNext()));
        }
        pRow.addView(pill("横屏观看", v -> toLandscape()));
        pRow.addView(pill(fmtRate(rate), v -> toggleRatePanel()));
        pRow.addView(pill("关闭", v -> finish()));
        pEp.setText(total > 0
                ? ("第 " + (index + 1) + " / " + total + " 集 · 上滑换下一集")
                : "上滑换一部 · 点「横屏观看」转大屏");
    }

    /* ───────── 刷剧竖屏版式（照红果/抖音那种单列做的） ───────── */

    private void buildFeedUi(FrameLayout root, String title, String blurbIn) {
        final int side = Ui.dp(this, 16);

        // ── 顶栏：☰ ｜ 推荐 ｜ ✕
        fbTop = new LinearLayout(this);
        fbTop.setOrientation(LinearLayout.HORIZONTAL);
        fbTop.setGravity(Gravity.CENTER_VERTICAL);
        fbTop.setPadding(side - Ui.dp(this, 4), 0, side - Ui.dp(this, 8), 0);

        TextView menu = new TextView(this);
        menu.setText("☰");
        menu.setTextSize(20f);
        menu.setTextColor(0xFFF7F2E8);
        menu.setPadding(Ui.dp(this, 4), Ui.dp(this, 6), Ui.dp(this, 4), Ui.dp(this, 6));
        menu.setOnClickListener(v -> feedDetail());
        fbMenu = menu;
        fbTop.addView(menu);

        // 中间这条「推荐」是版式里的位置标识，底下压一条橙色短横，跟参考图那排 tab 一样
        FrameLayout tab = new FrameLayout(this);
        TextView tabTx = new TextView(this);
        tabTx.setText("推荐");
        tabTx.setTextSize(16.5f);
        tabTx.setTextColor(0xFFFFFFFF);
        tabTx.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tabTx.setShadowLayer(8, 0, 1, 0x99000000);
        tabTx.setGravity(Gravity.CENTER_HORIZONTAL);
        tab.addView(tabTx, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        View tabLine = new View(this);
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(0xFFFF7A45);
        lbg.setCornerRadius(Ui.dp(this, 2));
        tabLine.setBackground(lbg);
        FrameLayout.LayoutParams tllp = new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 3));
        tllp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tab.addView(tabLine, tllp);
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(Ui.dp(this, 56),
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.leftMargin = Ui.dp(this, 12);
        fbTop.addView(tab, tabLp);

        fbTop.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        TextView close = new TextView(this);
        close.setText("✕");
        close.setTextSize(15f);
        close.setGravity(Gravity.CENTER);
        close.setTextColor(0xFFF7F2E8);
        GradientDrawable cbg = new GradientDrawable();
        cbg.setShape(GradientDrawable.OVAL);
        cbg.setColor(0x59000000);
        cbg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        close.setBackground(cbg);
        close.setOnClickListener(v -> finish());
        fbClose = close;
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
        fbTop.addView(close, clp);

        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP;
        tlp.topMargin = statusBarH() + Ui.dp(this, 8);
        root.addView(fbTop, tlp);

        // ── 右侧动作栏：收藏 / 剧集 / 倍速 / 不感兴趣
        fbRail = new LinearLayout(this);
        fbRail.setOrientation(LinearLayout.VERTICAL);
        fbRail.setGravity(Gravity.CENTER_HORIZONTAL);

        LinearLayout fav = railBlock("☆", "收藏", 25f, v -> feedFav());
        fbStarIcon = (TextView) fav.getTag();
        fbStarLabel = (TextView) fav.getChildAt(1);
        railAdd(fbRail, fav, 0);
        railAdd(fbRail, railBlock("▤", "剧集", 22f, v -> feedDetail()), 14);
        LinearLayout rateBlk = railBlock(fmtRate(rate), "倍速", 18f, v -> toggleRatePanel());
        fbRateIcon = (TextView) rateBlk.getTag();
        fbRateLabel = (TextView) rateBlk.getChildAt(1);
        railAdd(fbRail, rateBlk, 14);
        railAdd(fbRail, railBlock("✕", "不感兴趣", 20f, v -> feedNope()), 14);

        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.BOTTOM | Gravity.END;
        rlp.rightMargin = Ui.dp(this, 8);
        rlp.bottomMargin = Ui.dp(this, 200);   // 等底下那块量完再按实际高度校正
        root.addView(fbRail, rlp);

        // ── 底部：全屏观看 / 标题 / 标签 / 简介 / 整剧入口 / 细进度条
        fbBottom = new LinearLayout(this);
        fbBottom.setOrientation(LinearLayout.VERTICAL);
        fbBottom.setPadding(side, 0, side, 0);

        TextView full = new TextView(this);
        full.setText("▭  全屏观看");
        full.setTextSize(12.5f);
        full.setTextColor(0xFFF7F2E8);
        full.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        GradientDrawable fbg = new GradientDrawable();
        fbg.setColor(0x66000000);
        fbg.setCornerRadius(Ui.dp(this, 20));
        fbg.setStroke(Ui.dp(this, 1), 0x26FFFFFF);
        full.setBackground(fbg);
        full.setOnClickListener(v -> toLandscape());
        fbFull = full;
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.CENTER_HORIZONTAL;
        flp.topMargin = Ui.dp(this, 12);
        fbBottom.addView(full, flp);

        LinearLayout tRow = new LinearLayout(this);
        tRow.setOrientation(LinearLayout.HORIZONTAL);
        tRow.setGravity(Gravity.CENTER_VERTICAL);
        pTitle = new TextView(this);
        pTitle.setText(title == null ? "" : title);
        pTitle.setTextColor(0xFFFCF8F0);
        pTitle.setTextSize(17f);
        pTitle.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        pTitle.setSingleLine(true);
        pTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tRow.addView(pTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextSize(20f);
        arrow.setTextColor(0xB3FFFFFF);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Ui.dp(this, 6);
        tRow.addView(arrow, alp);
        tRow.setOnClickListener(v -> feedDetail());
        fbTitleRow = tRow;
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = Ui.dp(this, 14);
        trlp.rightMargin = Ui.dp(this, 56);   // 右边给动作栏让出一列，别让字压到图标底下
        fbBottom.addView(tRow, trlp);

        fbTags = new LinearLayout(this);
        fbTags.setOrientation(LinearLayout.HORIZONTAL);
        fbEpChip = chip("第 1 集");
        fbSumChip = chip("短剧");
        fbTags.addView(fbEpChip);
        fbTags.addView(fbSumChip);
        fbTags.addView(chip("上滑换剧"));
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tagLp.topMargin = Ui.dp(this, 9);
        tagLp.rightMargin = Ui.dp(this, 56);
        fbBottom.addView(fbTags, tagLp);

        pBlurb = new TextView(this);
        pBlurb.setTextColor(0xB3F2ECE2);
        pBlurb.setTextSize(12.5f);
        pBlurb.setLineSpacing(Ui.dp(this, 2), 1f);
        pBlurb.setText(blurbIn == null ? "" : blurbIn);
        pBlurb.setMaxLines(2);
        pBlurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
        pBlurb.post(() -> {
            // 排版完再看一眼：没超出两行就把「展开」收起来
            if (fbExpand == null || pBlurb.getLayout() == null) return;
            boolean over = pBlurb.getMaxLines() == 2 && pBlurb.getLayout().getLineCount() > 2;
            fbExpand.setVisibility(over ? View.VISIBLE : View.GONE);
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 9);
        blp.rightMargin = Ui.dp(this, 56);
        fbBottom.addView(pBlurb, blp);

        fbExpand = new TextView(this);
        fbExpand.setText("展开");
        fbExpand.setTextSize(12f);
        fbExpand.setTextColor(0xFFE8B98A);
        fbExpand.setPadding(0, Ui.dp(this, 4), 0, 0);
        fbExpand.setOnClickListener(v -> {
            boolean open = pBlurb.getMaxLines() != 2;
            pBlurb.setMaxLines(open ? 2 : 9);
            pBlurb.setEllipsize(open ? android.text.TextUtils.TruncateAt.END : null);
            fbExpand.setText(open ? "展开" : "收起");
        });
        fbBottom.addView(fbExpand, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // ▶ 观看完整短剧 · 全 N 集  ›
        // 这条和下面的进度条钉在屏幕最底下，跟信息块分开走（换个画面比例也不会挤在一起）
        fbFoot = new LinearLayout(this);
        fbFoot.setOrientation(LinearLayout.VERTICAL);
        fbFoot.setPadding(side, 0, side, 0);

        fbEntry = new LinearLayout(this);
        fbEntry.setOrientation(LinearLayout.HORIZONTAL);
        fbEntry.setGravity(Gravity.CENTER_VERTICAL);
        fbEntry.setPadding(Ui.dp(this, 10), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        GradientDrawable ebg = new GradientDrawable();
        ebg.setColor(0x1FFFFFFF);
        ebg.setCornerRadius(Ui.dp(this, 10));
        fbEntry.setBackground(ebg);
        fbEntry.setOnClickListener(v -> feedDetail());

        TextView play = new TextView(this);
        play.setText("▶");
        play.setTextSize(10f);
        play.setGravity(Gravity.CENTER);
        play.setTextColor(0xFF1B1B1B);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setShape(GradientDrawable.OVAL);
        pbg.setColor(0xFFFFFFFF);
        play.setBackground(pbg);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22));
        fbEntry.addView(play, plp);

        fbEntryText = new TextView(this);
        fbEntryText.setText("观看完整短剧");
        fbEntryText.setTextSize(13f);
        fbEntryText.setTextColor(0xFFF2ECE2);
        fbEntryText.setSingleLine(true);
        fbEntryText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams etlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        etlp.leftMargin = Ui.dp(this, 9);
        fbEntry.addView(fbEntryText, etlp);

        TextView chev = new TextView(this);
        chev.setText("›");
        chev.setTextSize(18f);
        chev.setTextColor(0x99FFFFFF);
        fbEntry.addView(chev);

        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        elp.topMargin = Ui.dp(this, 12);
        fbFoot.addView(fbEntry, elp);

        // 常显细进度条：不挡画面也不用点出来，完整控制条仍然只在单击时出现
        fbBar = new Bar(this);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 3));
        blp2.topMargin = Ui.dp(this, 10);
        fbFoot.addView(fbBar, blp2);

        // 信息块紧贴视频下沿（位置在 fit() 里按画面尺寸算），最下面那条入口和进度条钉在屏幕底
        FrameLayout.LayoutParams blpp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blpp.gravity = Gravity.TOP;
        blpp.topMargin = Ui.dp(this, 420);
        root.addView(fbBottom, blpp);

        FrameLayout.LayoutParams ftlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftlp.gravity = Gravity.BOTTOM;
        ftlp.bottomMargin = Ui.dp(this, 34);
        root.addView(fbFoot, ftlp);

        refreshFeedMeta();

        // 动作栏贴着信息块的下沿，等信息块量完再对位（换机型/字号也不会压住文字）
        fbBottom.post(() -> alignRail());
    }

    /** 把信息块摆到画面下沿；画面比例变了（换剧）也要重摆。 */
    private void placeFeedInfo() {
        if (fbBottom == null || video == null) return;
        ViewGroup.LayoutParams vp = video.getLayoutParams();
        if (!(vp instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) vp;
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) fbBottom.getLayoutParams();
        int want = vlp.topMargin + vlp.height + Ui.dp(this, 6);
        // 别顶到底部入口上去：实在放不下就往上收一点
        int max = screenPx()[1] - fbFoot.getHeight() - Ui.dp(this, 150);
        if (max > 0 && want > max) want = max;
        if (blp.topMargin == want) { alignRail(); return; }
        blp.topMargin = want;
        fbBottom.setLayoutParams(blp);
        fbBottom.post(() -> alignRail());
    }

    private void alignRail() {
        if (fbRail == null || fbBottom == null || fbRail.getParent() == null) return;
        ViewGroup.LayoutParams p = fbRail.getLayoutParams();
        if (!(p instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams rl = (FrameLayout.LayoutParams) p;
        int[] scr = screenPx();
        int[] loc = new int[2];
        fbBottom.getLocationInWindow(loc);
        int infoBottom = loc[1] + fbBottom.getHeight();

        // 动作栏别压到画面上：至少让它的顶从画面下沿开始，然后尽量贴着信息块下沿
        int videoBottom = 0;
        ViewGroup.LayoutParams vp = video.getLayoutParams();
        if (vp instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) vp;
            videoBottom = vlp.topMargin + vlp.height;
        }
        int railH = fbRail.getHeight();
        int bottom = Math.max(infoBottom, videoBottom + railH);
        int footTop = scr[1];
        if (fbFoot != null) {
            int[] fl = new int[2];
            fbFoot.getLocationInWindow(fl);
            if (fl[1] > 0) footTop = fl[1];
        }
        bottom = Math.min(bottom + Ui.dp(this, 2), Math.max(0, footTop - Ui.dp(this, 6)));
        int want = Math.max(0, scr[1] - bottom);
        if (rl.bottomMargin == want) return;
        rl.bottomMargin = want;
        fbRail.setLayoutParams(rl);
    }

    /** 右侧动作栏的一格：上面大图标，下面小字，跟参考图那种一列一样。 */
    private LinearLayout railBlock(String icon, String label, float iconSize, View.OnClickListener l) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER_HORIZONTAL);
        b.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));

        TextView ic = new TextView(this);
        ic.setText(icon);
        ic.setTextSize(iconSize);
        ic.setGravity(Gravity.CENTER);
        ic.setTextColor(0xFFFFFFFF);
        ic.setShadowLayer(7, 0, 1, 0xB3000000);
        b.addView(ic);

        TextView lb = new TextView(this);
        lb.setText(label);
        lb.setTextSize(10f);
        lb.setGravity(Gravity.CENTER);
        lb.setTextColor(0xE6FFFFFF);
        lb.setShadowLayer(7, 0, 1, 0xB3000000);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.topMargin = Ui.dp(this, 2);
        b.addView(lb, llp);

        b.setTag(ic);
        b.setOnClickListener(l);
        return b;
    }

    private void railAdd(LinearLayout rail, View v, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(this, topDp);
        rail.addView(v, lp);
    }

    /** 小标签：第 N 集 / 全 N 集 / 上滑换剧 */
    private TextView chip(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11f);
        t.setTextColor(0xD9FFFFFF);
        t.setPadding(Ui.dp(this, 9), Ui.dp(this, 4), Ui.dp(this, 9), Ui.dp(this, 4));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x26FFFFFF);
        bg.setCornerRadius(Ui.dp(this, 6));
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 6);
        t.setLayoutParams(lp);
        return t;
    }

    /** 换剧/换集后把标签和整剧入口的文字对齐到当前这部。 */
    private void refreshFeedMeta() {
        if (!feedMode) return;
        if (fbEpChip != null) fbEpChip.setText("第 " + (index + 1) + " 集");
        if (fbSumChip != null) fbSumChip.setText(total > 0 ? "全 " + total + " 集" : "短剧");
        if (fbEntryText != null) {
            fbEntryText.setText(total > 0 ? ("观看完整短剧 · 全" + total + "集") : "观看完整短剧");
        }
    }

    /* ───────── 刷剧 ───────── */

    /** 切到「下一部剧」：用网页备好的第 1 集（真在放视频，不是封面） */
    private void goNextFeed() {
        if (feedNextUrl == null) {
            bounceBack();
            RoomWebActivity.js("window.__vodFeedNeedNext&&window.__vodFeedNeedNext('" + feedId + "')");
            return;
        }
        feedHist.add(new String[]{feedUrl, pTitle.getText().toString(),
                pBlurb == null ? "" : pBlurb.getText().toString(),
                String.valueOf(total), feedId});
        String u = feedNextUrl, t = feedNextTitle, b = feedNextBlurb, id = feedNextId;
        int tot = feedNextTotal;
        feedNextUrl = null; feedNextTitle = ""; feedNextBlurb = ""; feedNextId = ""; feedNextTotal = 0;
        feedUrl = u; feedId = id;
        pTitle.setText(t == null ? "" : t);
        if (pBlurb != null) pBlurb.setText(b == null ? "" : b);
        total = tot; index = 0;
        refreshBar();
        updateEpLabel();
        refreshFeedMeta();
        try {
            curUri = Uri.parse(u);
            errCount = 0;
            video.setVideoURI(curUri);
            video.start();
        } catch (Throwable e) {
            RoomWebActivity.js("window.__vodFeedNeedNext&&window.__vodFeedNeedNext('" + feedId + "')");
            return;
        }
        setFeedFav(false);
        RoomWebActivity.js("window.__vodFeedShown&&window.__vodFeedShown('" + feedId + "')");
        quietController(false);
        hideHintSoon();
    }

    /** 下滑回上一部（原生自己记着走过的路，不用问网页） */
    private void goPrevFeed() {
        if (feedHist.isEmpty()) { bounceBack(); return; }
        String[] h = feedHist.remove(feedHist.size() - 1);
        feedUrl = h[0]; feedId = h[4];
        pTitle.setText(h[1]);
        if (pBlurb != null) pBlurb.setText(h[2]);
        total = Integer.parseInt(h[3]); index = 0;
        refreshBar();
        updateEpLabel();
        refreshFeedMeta();
        try {
            curUri = Uri.parse(feedUrl);
            errCount = 0;
            video.setVideoURI(curUri);
            video.start();
        } catch (Throwable e) { return; }
        setFeedFav(false);
        RoomWebActivity.js("window.__vodFeedShown&&window.__vodFeedShown('" + feedId + "')");
        quietController(false);
        hideHintSoon();
    }

    private void feedFav() {
        android.util.Log.d("DFZPLAY", "feedFav id=" + feedId);
        if (feedId.isEmpty()) return;
        RoomWebActivity.js("window.__vodFeedFav&&window.__vodFeedFav('" + feedId + "')");
    }

    private void feedNope() {
        if (feedId.isEmpty()) return;
        android.util.Log.d("DFZPLAY", "feedNope id=" + feedId + " nextReady=" + (feedNextUrl != null));
        RoomWebActivity.js("window.__vodFeedNope&&window.__vodFeedNope('" + feedId + "')");
        if (feedNextUrl == null) {
            // 下一部还没解开：先等它，备好自动翻过去（用户只点一次）
            pendingSkip = true;
            showHint("换一部，正在准备…");
            RoomWebActivity.js("window.__vodFeedNeedNext&&window.__vodFeedNeedNext('" + feedId + "')");
            return;
        }
        goNextFeed();
    }

    private void feedDetail() {
        if (feedId.isEmpty()) return;
        RoomWebActivity.js("window.__vodFeedOpen&&window.__vodFeedOpen('" + feedId + "')");
        finish();
    }

    void setFeedFav(boolean on) {
        android.util.Log.d("DFZPLAY", "setFeedFav " + on);
        if (fbStarIcon != null) fbStarIcon.setText(on ? "★" : "☆");
        if (fbStarLabel != null) fbStarLabel.setText(on ? "已收藏" : "收藏");
        if (fFavBtn != null) fFavBtn.setText(on ? "已收藏" : "收藏");
    }

    void onFeedNext(final String url, final String t, final String b, final int tot, final String id) {
        feedNextUrl = url; feedNextTitle = t; feedNextBlurb = b; feedNextTotal = tot; feedNextId = id;
        if (pendingSkip) {
            pendingSkip = false;
            ui.postDelayed(new Runnable() { public void run() { if (feedNextUrl != null) goNextFeed(); } }, 80);
        }
    }

    static void pushFeedNext(final String url, final String t, final String b, final int tot, final String id) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() { public void run() { a.onFeedNext(url, t, b, tot, id); } });
    }

    static void pushFeedFav(final boolean on) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() { public void run() { a.setFeedFav(on); } });
    }

    /** 从竖屏壳子切到横屏全屏（之后按横屏那套布局走，不再回来） */
    private void toLandscape() {
        portrait = false;
        rotated = true;
        if (pPanel != null) pPanel.setVisibility(View.GONE);
        // 竖屏那套（刷剧的顶栏/动作栏/信息块/底部入口）一起收起来，横屏只留画面上那两排按钮
        if (fbTop != null) fbTop.setVisibility(View.GONE);
        if (fbRail != null) fbRail.setVisibility(View.GONE);
        if (fbBottom != null) fbBottom.setVisibility(View.GONE);
        if (fbFoot != null) fbFoot.setVisibility(View.GONE);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        refreshBar();
        if (headBox != null) headBox.setVisibility(View.VISIBLE);
        if (barBox != null) barBox.setVisibility(View.VISIBLE);
        ui.postDelayed(this::fit, 260);
        RoomWebActivity.js("window.__vodLandUser&&window.__vodLandUser()");
    }

    private TextView pill(String text, View.OnClickListener l) {        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xE6EFE9DF);
        t.setTextSize(11.5f);
        t.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x73000000);
        bg.setCornerRadius(Ui.dp(this, 14));
        bg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        t.setBackground(bg);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = Ui.dp(this, 6);
        t.setLayoutParams(lp);
        t.setOnClickListener(l);
        return t;
    }


    /** 集数标签只认原生自己的 index：网页推来的 sub 串号时不能信。 */
    private void updateEpLabel() {
        if (epView == null) return;
        epView.setText(total > 0 ? ("第 " + (index + 1) + " / " + total + " 集") : "");
    }

    private void plog(String s) {
        Log.d("DFZPLAY", s + " | idx=" + index + "/" + total
                + " next=" + (nextUrl != null) + " prev=" + (prevUrl != null)
                + " pendN=" + pendingNext + " pendP=" + pendingPrev);
    }


    /* ───────── 倍速 ───────── */

    private static String fmtRate(float r) {
        if (Math.abs(r - Math.round(r)) < 0.01f) return Math.round(r) + "×";
        String t = String.valueOf(r);
        return t + "×";
    }

    private void toggleRatePanel() {
        if (ratePanel == null) return;
        boolean show = ratePanel.getVisibility() != View.VISIBLE;
        ratePanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) showRateSelected();
    }

    private void showRateSelected() {
        if (rateBtn != null) rateBtn.setText(fmtRate(rate));
        if (rateBar != null) {
            int p = Math.round((rate - 0.5f) / 0.25f);
            if (p < 0) p = 0;
            if (p > rateBar.getMax()) p = rateBar.getMax();
            rateBar.setProgress(p);
        }
        if (rateLabel != null) rateLabel.setText("倍速 " + fmtRate(rate));
    }

    /** 真正改播放速度。MediaPlayer 的 setPlaybackParams 会把暂停的拉起来，所以先记住状态。 */
    private void setRate(float r) {
        if (r < 0.25f) r = 0.25f;
        if (r > 5f) r = 5f;
        rate = r;
        LAST_RATE = r;
        if (rateBtn != null) rateBtn.setText(fmtRate(r));
        if (rateLabel != null) rateLabel.setText("倍速 " + fmtRate(r));
        if (fbRateIcon != null) fbRateIcon.setText(fmtRate(r));
        if (mp == null) return;
        try {
            boolean playing = video.isPlaying();
            android.media.PlaybackParams pp = mp.getPlaybackParams();
            pp.setSpeed(r);
            mp.setPlaybackParams(pp);
            if (!playing) mp.pause();
        } catch (Throwable ignored) { }
    }

    /* ───────── 手势 ───────── */

    private int[] screenPx() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private void showHint(String s) {
        if (hint == null) return;
        hint.setText(s);
        hint.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideHintRun);
    }

    private final Runnable hideHintRun = new Runnable() {
        public void run() { if (hint != null) hint.setVisibility(View.GONE); }
    };

    private void hideHintSoon() {
        ui.removeCallbacks(hideHintRun);
        ui.postDelayed(hideHintRun, 550);
    }

    private static String clock(int ms) {
        if (ms < 0) ms = 0;
        int s = ms / 1000;
        return String.format("%02d:%02d", s / 60, s % 60);
    }

    private void setVolume(int idx) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (idx < 0) idx = 0;
            if (idx > max) idx = max;
            am.setStreamVolume(AudioManager.STREAM_MUSIC, idx, 0);
            showHint("音量 " + Math.round(idx * 100f / Math.max(1, max)) + "%");
        } catch (Throwable ignored) { }
    }

    private void setBrightness(float v) {
        if (v < 0.02f) v = 0.02f;
        if (v > 1f) v = 1f;
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = v;
        getWindow().setAttributes(lp);
        showHint("亮度 " + Math.round(v * 100) + "%");
    }

    private float curBrightness() {
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        return lp.screenBrightness > 0 ? lp.screenBrightness : 0.5f;
    }

    private final Runnable holdRun = new Runnable() {
        public void run() {
            if (gMode != 0) return;
            gMode = 4;
            rateBeforeHold = rate;      // 松手要回到长按之前的那个速度
            setRate(2f);
            showHint("2× 加速中，松手恢复");
        }
    };

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        int act = ev.getActionMasked();
        int[] scr = screenPx();
        if (act == MotionEvent.ACTION_DOWN) {
            gx = ev.getX();
            gy = ev.getY();
            gSkip = false;
            // 顶栏按钮、右侧动作栏、底部信息块的点击照常交给子 View，别把点击吃掉
            // （只认真正的按钮，别整片区域都吞掉，不然画面下半截就滑不动了）
            if (hit(ratePanel, ev) || hit(barBox, ev) || hit(pPanel, ev) || hit(headBox, ev)
                    || hit(fbMenu, ev) || hit(fbClose, ev) || hit(fbFull, ev)
                    || hit(fbTitleRow, ev) || hit(fbEntry, ev) || hit(fbRail, ev)) {
                gSkip = true;
                ui.removeCallbacks(holdRun);
                return super.dispatchTouchEvent(ev);
            }
            gT0 = System.currentTimeMillis();
            gMode = 0;
            try { gStartPos = video.getCurrentPosition(); } catch (Throwable ignored) { }
            gPreview = gStartPos;
            ui.removeCallbacks(holdRun);
            if (ratePanel != null && ratePanel.getVisibility() == View.VISIBLE) {
                ratePanel.setVisibility(View.GONE);
            }
            ui.postDelayed(holdRun, 430);
            // ★ 从这一下开始自己接管：VideoView 收到 DOWN 会顺手把进度条顶出来，
            //   于是「一滑就弹进度条」。只有真正的点击才把它叫出来（见 UP 分支）。
            return true;
        }
        if (gSkip) return super.dispatchTouchEvent(ev);
        if (act == MotionEvent.ACTION_MOVE) {
            float dx = ev.getX() - gx, dy = ev.getY() - gy;
            if (gMode == 0) {
                float ax = Math.abs(dx), ay = Math.abs(dy);
                if (ax > Ui.dp(this, 16) && ax > ay * 1.15f) {
                    gMode = 1;
                    ui.removeCallbacks(holdRun);
                } else if (ay > Ui.dp(this, 22)) {
                    // 上下滑就一件事：换一集（抖音/红果那种竖向翻页）
                    ui.removeCallbacks(holdRun);
                    gMode = 5;
                }
            }
            if (gMode == 5) {
                // 跟手：按 0.55 的阻尼拖，最多拖到半屏，别把画面拖飞
                float t = dy * 0.55f;
                float lim = scr[1] * 0.5f;
                if (t < -lim) t = -lim;
                if (t > lim) t = lim;
                if (dy < 0 && !hasNext()) t = 0;        // 没有下一集就不许往上拖
                if (dy > 0 && !hasPrevReady()) t = 0;   // 上一集还没备好就先别动
                if (video != null) video.setTranslationY(t);
                return true;
            }
            if (gMode == 1) {
                // 横滑：整屏宽度大约 ±90 秒，松手才真的跳
                int delta = (int) (dx / Math.max(1, scr[0]) * 90000);
                gPreview = Math.max(0, gStartPos + delta);
                int dur = 0;
                try { dur = video.getDuration(); } catch (Throwable ignored) { }
                if (dur > 0) gPreview = Math.min(dur - 1, gPreview);
                showHint(clock(gPreview) + " / " + clock(dur) + (delta >= 0 ? "  ⏩ +" : "  ⏪ ") + Math.abs(delta / 1000) + "s");
                return true;
            }
            if (gMode == 4) return true;
            return super.dispatchTouchEvent(ev);
        }
        if (act == MotionEvent.ACTION_UP) {
            ui.removeCallbacks(holdRun);
            long dt = System.currentTimeMillis() - gT0;
            plog("up m=" + gMode + " dx=" + (int) (ev.getX() - gx) + " dy=" + (int) (ev.getY() - gy) + " dt=" + dt);
            if (gMode == 1) {
                try { video.seekTo(gPreview); } catch (Throwable ignored) { }
                showHint("已跳到 " + clock(gPreview));
                hideHintSoon();
                gMode = 0;
                return true;
            }
            if (gMode == 4) {
                setRate(rateBeforeHold);
                hideHintSoon();
                gMode = 0;
                return true;
            }
            if (gMode == 5) {
                float dyf = ev.getY() - gy;
                int h = scr[1];
                gMode = 0;
                if (Math.abs(dyf) > h * 0.12f) {
                    if (dyf < 0) {
                        if (hasNext()) { slidePage(-h, true); return true; }
                        // 下一部/下一集还没备好：先弹回去，同时催网页去备，下次一滑就走
                        if (feedMode) {
                            RoomWebActivity.js("window.__vodFeedNeedNext&&window.__vodFeedNeedNext('" + feedId + "')");
                        } else if (index + 1 < total) {
                            RoomWebActivity.js("window.__vodNeedNext&&window.__vodNeedNext(" + (index + 1) + ")");
                        }
                    } else {
                        if (hasPrevReady()) { slidePage(h, false); return true; }
                        if (!feedMode) warmPrev();
                    }
                }
                bounceBack();
                return true;
            }
            boolean tap = dt < 280 && Math.abs(ev.getX() - gx) < Ui.dp(this, 12)
                    && Math.abs(ev.getY() - gy) < Ui.dp(this, 12);
            if (tap) {
                long now = System.currentTimeMillis();
                if (now - lastTap < 340) {   // 双击暂停/继续
                    lastTap = 0;
                    gMode = 0;
                    if (video.isPlaying()) { video.pause(); showHint("⏸ 已暂停"); }
                    else { video.start(); showHint("▶ 播放"); }
                    hideHintSoon();
                    return true;
                }
                lastTap = now;
                toggleControls();            // 只有单击才把进度条叫出来/收回去
            }
            gMode = 0;
            return super.dispatchTouchEvent(ev);
        }
        if (gSkip) { gSkip = false; return super.dispatchTouchEvent(ev); }
        if (act == MotionEvent.ACTION_CANCEL) {
            ui.removeCallbacks(holdRun);
            if (gMode == 4) setRate(rateBeforeHold);
            if (gMode == 1) { try { video.seekTo(gPreview); } catch (Throwable ignored) { } }
            gMode = 0;
            hideHintSoon();
        }
        return super.dispatchTouchEvent(ev);
    }

    /** 让网页顺手把上一集也取过来：上滑换集才不用等。 */
    private void warmPrev() {
        if (!hongguo || index <= 0) return;
        RoomWebActivity.js("window.__vodNeedPrev&&window.__vodNeedPrev(" + (index - 1) + ")");
    }

    private boolean hit(View v, MotionEvent ev) {
        if (v == null || v.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        v.getLocationInWindow(loc);
        return ev.getX() >= loc[0] && ev.getX() <= loc[0] + v.getWidth()
                && ev.getY() >= loc[1] && ev.getY() <= loc[1] + v.getHeight();
    }

    /** 单击屏幕：进度条跟着显/隐，顶上的按钮一起走。 */
    private void toggleControls() {
        if (controller == null) return;
        if (controller.isShowing()) controller.hide();
        else controller.show(3000);
        final boolean show = controller.isShowing();
        if (portrait) return;   // 竖屏壳子里不需要那两条
        if (headBox != null) headBox.setVisibility(show ? View.VISIBLE : View.GONE);
        if (barBox != null) barBox.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private boolean hasNext() {
        if (feedMode) return feedNextUrl != null;
        // 只认「地址已经备好」：没备好就滑过去会黑着半屏干等，不如先弹回来
        return hongguo && nextUrl != null;
    }

    private boolean hasPrevReady() {
        if (feedMode) return !feedHist.isEmpty();
        return hongguo && index > 0 && prevUrl != null;
    }

    /** 松手没到阈值：弹回原位。 */
    private void bounceBack() {
        if (video == null) return;
        video.animate().translationY(0).setDuration(150).start();
    }

    /**
     * 一次完整的「上下滑换集」：旧画面顺着手指滑出屏幕，换完源新画面从另一侧滑进来。
     * 和红果那种竖向分页一个手感，但这里是同一个播放器原地换源，不重开 Activity。
     */
    private void slidePage(final int outY, final boolean next) {
        if (video == null) { if (next) goNext(); else goPrev(); return; }
        video.animate().translationY(outY).setDuration(150).withEndAction(new Runnable() {
            public void run() {
                if (next) goNext(); else goPrev();
                // 旧画面从下往上滑出去，新画面就从下往上滑进来（反过来同理）
                video.setTranslationY(-outY);
                video.animate().translationY(0).setDuration(170).start();
            }
        }).start();
    }

    private void openExternal(String url) {
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.setDataAndType(Uri.parse(url), "video/*");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(Intent.createChooser(i, "用哪个播放器"));
            finish();
        } catch (Throwable t) {
            tip.setText("这条流放不了，换一条线路试试");
        }
    }

    /** 按视频比例把画面塞进屏幕（contain），烧在画面里的字幕不会被裁。 */
    private void fit() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (portrait) {
            int W = dm.widthPixels, H = dm.heightPixels;
            if (vw > 0 && vh > 0) {
                if (feedMode) {
                    // 刷剧：画面水平铺满，垂直略偏上（下面要留标题/简介/整剧入口）
                    float s = Math.min((float) W / vw, (float) (H * 0.52f) / vh);
                    lp.width = Math.round(vw * s);
                    lp.height = Math.round(vh * s);
                } else {
                    int areaH = (int) (H * 0.58f);
                    float s = Math.min((float) W / vw, (float) areaH / vh);
                    lp.width = Math.round(vw * s);
                    lp.height = Math.round(vh * s);
                }
            } else {
                lp.width = W;
                lp.height = Math.round(W * 9f / 16f);
            }
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            if (feedMode) {
                int top = (int) (H * 0.435f) - lp.height / 2;
                lp.topMargin = Math.max(Ui.dp(this, 52) + statusBarH(), top);
            } else {
                lp.topMargin = Math.max(0, (int) (H * 0.30f) - lp.height / 2);
            }
            video.setLayoutParams(lp);
            if (feedMode) placeFeedInfo();
            return;
        }
        if (vw <= 0 || vh <= 0) return;
        float scale = Math.min((float) dm.widthPixels / vw, (float) dm.heightPixels / vh);
        lp.width = Math.round(vw * scale);
        lp.height = Math.round(vh * scale);
        lp.gravity = Gravity.CENTER;
        lp.topMargin = 0;
        video.setLayoutParams(lp);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        video.postDelayed(this::fit, 120);
        if (fbBottom != null) fbBottom.postDelayed(this::alignRail, 220);
    }

    /** 底部细进度条：一直显示，不打扰画面；点屏幕才出完整控制条。 */
    static class Bar extends View {
        private float p = 0f;
        Bar(android.content.Context c) { super(c); }
        void setP(float v) {
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            if (Math.abs(v - p) < 0.0015f) return;
            p = v;
            invalidate();
        }
        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
            float r = h / 2f;
            pt.setColor(0x40FFFFFF);
            cv.drawRoundRect(0, 0, w, h, r, r, pt);
            if (p > 0.001f) {
                pt.setColor(0xFFFF7A45);
                cv.drawRoundRect(0, 0, Math.max(h, w * p), h, r, r, pt);
            }
        }
    }

    /** 状态栏高度：MIUI 上系统栏偶尔会被播放控件顶回来，顶部按钮不能贴着屏幕上边放。 */
    private int statusBarH() {
        try {
            int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
            if (id > 0) return getResources().getDimensionPixelSize(id);
        } catch (Throwable ignored) { }
        return Ui.dp(this, 24);
    }

    private void hideBars() {
        // IMMERSIVE_STICKY：MediaController 一弹出来会把系统栏顶回去，顶回去就把
        // 顶上的「下一集 / 倍速」压到状态栏底下点不到了，所以每次都要按回去
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }

    /**
     * 返回键：手动转过屏的，先退回竖屏（刷剧页/竖屏播放页），再按一次才退出播放器。
     * 不然在横屏里点返回会直接把整个播放器关掉，红果/抖音都是先回竖屏。
     */
    @Override
    public void onBackPressed() {
        if (!portrait) { toPortrait(); return; }
        finish();
    }

    /** 从横屏退回竖屏壳子（刷剧的话把竖屏那套 UI 原样摆回来，画面继续播不重开）。 */
    private void toPortrait() {
        portrait = true;
        rotated = true;
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (pPanel != null) pPanel.setVisibility(feedMode ? View.GONE : View.VISIBLE);
        if (fbTop != null) fbTop.setVisibility(View.VISIBLE);
        if (fbRail != null) fbRail.setVisibility(View.VISIBLE);
        if (fbBottom != null) fbBottom.setVisibility(View.VISIBLE);
        if (fbFoot != null) fbFoot.setVisibility(View.VISIBLE);
        // 竖屏壳子里不要横屏那两排按钮/控件
        if (headBox != null) headBox.setVisibility(View.GONE);
        if (barBox != null) barBox.setVisibility(View.GONE);
        if (ratePanel != null) ratePanel.setVisibility(View.GONE);
        hideBars();
        ui.postDelayed(this::fit, 280);
        ui.postDelayed(new Runnable() {
            public void run() {
                placeFeedInfo();
                alignRail();
            }
        }, 380);
        ui.postDelayed(this::refreshFeedMeta, 420);
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (hongguo) PetService.setHidden(true);
    }

    @Override
    protected void onPause() {
        // 看片中途切去别的 App（比如进游戏），把桌宠放出来
        if (hongguo) PetService.setHidden(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ticker.removeCallbacksAndMessages(null);
        if (CUR != null && CUR.get() == this) CUR = null;
        try { if (video != null) video.stopPlayback(); } catch (Throwable ignored) { }
        if (hongguo) PetService.setHidden(false);
        super.onDestroy();
    }
}
