package com.wuwu.dafeizhu;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.telephony.TelephonyManager;
import android.os.Build;
import android.os.Bundle;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.util.Log;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.MediaController;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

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

    private HgPlayerView video;   // 自带 ExoPlayer 内核，绕开系统那个会崩的解析器
    private TextView tip, titleView, epView;
    private TextView statusMini;          // 右上角小号时间 + 网络
    private long lastStatusMin = -1;
    private TextView dmCtlBtn;            // 进度条里的弹幕开关
    private int vw, vh;
    private boolean bareFull = false;     // 竖屏源就地铺满（不转横屏）
    private View fbScrim = null;          // 底部渐变遮罩
    private View fbFullExit = null;
    private LinearLayout bottomNavBox = null;
    private int fitW, fitH;               // 上次排版用的画面尺寸；和真实尺寸不一致就重排
    private Runnable aspectWatch = null;
    private Runnable prepareWatch = null;
    private long lastNextAsk = 0;         // 上次催下一集的时间，别把网页喊爆
    private long lastFeedWarm = 0;
    private boolean rotated = false;      // 用户手动转过屏，之后不再按画面方向自动转
    private int index = 0, total = 0;
    private boolean hongguo = false;
    private String playFid = "";          // 当前这部剧的 id：别的剧推来的集一律不收
    private String origin = "board";      // 从哪一层点进来的：board/detail/search/mine/feed/home

    /** 倍速 / 手势 */
    /* MediaPlayer 已经整条退场（见 HgPlayerView 的注释），留着这个字段只为兼容旧引用 */
    private float rate = 1f;
    private TextView rateBtn = null;
    private LinearLayout ratePanel = null;
    // 竖屏倍速：贴在右侧「倍速」按钮边上的小浮层，上下滑调速
    private LinearLayout rateV = null;
    private TextView rateVVal = null;
    private TextView rateHoldVal = null;
    private RateRailView rateRail = null;
    private float rateVStart = 1f;
    private int rateVY0 = 0;
    private boolean rateVDragging = false;
    /** 长按加速的倍率：可调、可记住（0 表示完全不加速，1.2~5 生效） */
    private float holdRate = 2f;
    private float holdStart = 2f;
    private int holdY0 = 0;
    private boolean holdDragged = false;
    /** 右侧「倍速」那格 / 浮层所在的竖条：在这里上下滑只调速，不翻页 */
    private LinearLayout railRateBlk = null;
    private float gRateY0 = 0f, gRateStart = 1f;

    /** 倍速浮层里的细竖轨：只负责画，手势统一由 Activity 的倍速区接管 */
    private static class RateRailView extends View {
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint thumb = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mark = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final float dp1;
        private float rate = 1f;
        RateRailView(Context c) {
            super(c);
            dp1 = c.getResources().getDisplayMetrics().density;
            track.setColor(0x38FFFFFF);
            fill.setColor(0xFFFF7A45);
            thumb.setColor(0xFFF7F2E8);
            mark.setColor(0x66FFFFFF);
        }
        void setRate(float r) {
            rate = Math.max(0.5f, Math.min(6f, r));
            invalidate();
        }
        @Override protected void onMeasure(int w, int h) {
            int dw = (int) (18 * dp1), dh = (int) (62 * dp1);
            setMeasuredDimension(resolveSize(dw, w), resolveSize(dh, h));
        }
        @Override protected void onDraw(Canvas c) {
            float x = getWidth() / 2f;
            float top = 5 * dp1, bottom = getHeight() - 5 * dp1;
            float cy = bottom - (rate - 0.5f) / 5.5f * (bottom - top);
            track.setStrokeWidth(Math.max(2f, 1.6f * dp1));
            c.drawLine(x, top, x, bottom, track);
            fill.setStrokeWidth(Math.max(2f, 1.8f * dp1));
            c.drawLine(x, top, x, cy, fill);
            // 1× 的位置留一颗小刻度，眼睛能认出常速在哪
            float y1 = bottom - (1f - 0.5f) / 5.5f * (bottom - top);
            c.drawCircle(x, y1, 2.2f * dp1, mark);
            c.drawCircle(x, cy, 5.2f * dp1, thumb);
        }
    }

    private final Runnable rateVHide = new Runnable() {
        public void run() { if (!rateVDragging && rateV != null) rateV.setVisibility(View.GONE); }
    };
    private TextView rateLabel = null;
    private android.widget.SeekBar rateBar = null;
    private TextView hint = null;
    private MediaController controller = null;   // 已弃用，保留字段防止旧代码引用
    private Ctl ctl = null;                      // 自制细控制条（系统那个又大又粗）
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
    /** 换集淡入要等新画面真的准备好再播，不然 220ms 淡完了还在黑屏。 */
    private boolean fadeInPending = false;
    /** 网页一次会推后面两三集，全存着：连点「下一集」不用再等解密 */
    private final java.util.HashMap<Integer, String> epCache = new java.util.HashMap<>();
    private final java.util.HashMap<Integer, String> epCacheSub = new java.util.HashMap<>();
    private boolean pendingNext = false;      // 点了下一集、地址还没到，先别关播放器
    private boolean pendingSkip = false;      // 点了「不感兴趣」，等下一部备好就自动翻过去
    private boolean pendingFeedNext = false;  // 上滑了但下一部还没解出来，备好就自动翻页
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
    private TextView fbTabText = null, fbDirChip = null, fbNextIcon = null, fbNextLabel = null;
    private View fbTabBox = null;
    private TextView fbEntryText = null, fbExpand = null, fbRateIcon = null, fbRateLabel = null;
    private TextView fbDmIcon = null, fbDmLabel = null, dmBarBtn = null;
    /** 手指按在底部系统手势区：整段手势交还给系统，不翻页 */
    private boolean gEdgeDown = false;
    private String expandFor = "";   // 「展开」是按哪段简介算出来的
    private TextView fbMenu = null;
    private View fbClose = null, fbFull = null, fbTitleRow = null, fbMine = null;
    private Bar fbBar = null;

    /* ── 系列剧：剧名上方的小条 + 底部「系列剧」面板 ──
       数据由网页的 sfSeriesOf() 算好（同 related_album_id 归组）后推过来，
       原生不碰红果签名，只负责画和点击。 */
    private LinearLayout fbSeriesBar = null;
    private TextView fbSeriesText = null;
    private View seriesHit = null;
    private String seriesFid = "";
    private JSONObject seriesData = null;
    private FrameLayout seriesSheet = null;
    private LinearLayout seriesSheetPanel = null;
    private boolean seriesWasPlaying = false;
    private LinearLayout seriesSheetBody = null;
    private boolean seriesLoading = false;
    private final android.util.LruCache<String, Bitmap> coverCache =
            new android.util.LruCache<String, Bitmap>(16 * 1024 * 1024) {
                protected int sizeOf(String k, Bitmap b) { return b == null ? 0 : b.getByteCount(); }
            };
    /* ── 刷剧：红果式全屏竖滑换剧（一屏一部，真在放视频） ── */
    private boolean feedMode = false;
    /** 这一集开始播的时刻：起播头几秒的自动重连不该弹「卡了一下」 */
    private long playStartedAt = 0;
    /** 刷剧顶栏那两个分类标签：live=真人剧，comic=漫剧 */
    private String feedKind = "live";
    private TextView kindLive, kindComic;
    private FrameLayout rootBox = null;
    private LinearLayout bottomNav = null;   // 整个播放器根容器（暂停图标要盖在上面）
    private boolean epMode = false;      // 完整剧情：从刷剧原地切过来，同剧连续看（版式一样，语义不同）
    private String feedId = "", feedUrl = "";
    private String feedNextUrl = null, feedNextTitle = "", feedNextBlurb = "", feedNextId = "";
    private int feedNextTotal = 0;
    // 再往后一部：播放当下就把「下面两部」都备着，滑起来不用等
    private String feedNext2Url = null, feedNext2Title = "", feedNext2Blurb = "", feedNext2Id = "";
    private int feedNext2Total = 0;
    /* 刷剧卡片队列：网页按「推荐列表下标」把下一部/下下部的元数据和解好的地址推过来。
       滑一下立刻翻页（没地址就先铺封面占位），不再「下一部马上来…」把手指弹回去。 */
    static final class FeedCard {
        String id = "", title = "", blurb = "", cover = "", url = "";
        int total = 0;
        FeedCard copy() {
            FeedCard c = new FeedCard();
            c.id = id; c.title = title; c.blurb = blurb; c.cover = cover; c.url = url; c.total = total;
            return c;
        }
    }
    private final java.util.HashMap<Integer, FeedCard> feedCards = new java.util.HashMap<>();
    private int feedIndex = 0;          // 当前在网页推荐列表里的位置
    private int awaitingFeed = -1;      // 占位页正在等哪一格的地址
    private FrameLayout phBox = null;   // 换剧占位层（封面 + 剧名 + 正在接入）
    private ImageView phCover = null;
    private TextView phTitle = null, phTip = null;
    private final java.util.ArrayList<String[]> feedHist = new java.util.ArrayList<>();
    private static float LAST_RATE = 1f;      // 换播放器实例（上一集/下一集全新开）也要记住倍速
    private String nextSub = "";
    private boolean prefetchFired = false;
    // 红果弹幕（官方评论流，带时间轴）
    private DanmakuView dmView = null;
    private boolean dmOn = true;
    private TextView cmDmBtn = null;
    private FrameLayout cmPanel = null;
    private Uri curUri = null;        // 当前这条流，出错重试用
    private boolean netPausedNotice = false;
    private Uri appliedUri = null;    // 播放器真正吃进去的上一条流：换走就删它的缓存
    private int errCount = 0;
    private long lastSetUriAt = 0;   // 忽略「上一次源被顶掉」抛上来的假错误
    private int epWait = -1;         // 正在等第几集的地址（连滑时只在等最后一格）
    private int epWaitTries = 0;
    private static final int EP_TRIES_MAX = 8;
    private TextView phRetry = null, phNext = null;
    private View phActions = null;
    /**
     * 一整集的恢复器：不跳集，只在本集上换线路重试。
     * 之前这里是「9 秒不来就翻下一集」—— 第 2 集片源抽风时用户会被直接甩到第 3 集，
     * 这是错的：同一集换条线路往往就通了，实在不行也要让用户自己决定「重试 / 下一集」。
     */
    private final Runnable epWaitTimeout = new Runnable() {
        public void run() {
            if (epWait < 0) return;
            final int ep = epWait;
            if (epWaitTries >= EP_TRIES_MAX) {
                showEpError(ep, "换了 " + EP_TRIES_MAX + " 次线路，还没接上");
                return;
            }
            epWaitTries++;
            plog("ep retry " + epWaitTries + "/" + EP_TRIES_MAX + " ep=" + ep);
            if (phBox != null && phBox.getVisibility() == View.VISIBLE) {
                phTip.setText("第 " + (ep + 1) + " 集 · 正在换线路重试 "
                        + epWaitTries + "/" + EP_TRIES_MAX + "…");
            }
            setPhActions(false, false);
            RoomWebActivity.js("window.__vodRetryCur&&window.__vodRetryCur(" + ep + ",1)");
            ui.postDelayed(this, epWaitTries <= 2 ? 4500 : 6000);
        }
    };
    private final android.os.Handler ticker = new android.os.Handler(android.os.Looper.getMainLooper());

    /** 当前这一个播放器实例：网页要把「下一集地址」塞进来，只能找到它。 */
    private static java.lang.ref.WeakReference<VideoActivity> CUR = null;

    static void pushNext(final String url, final int idx, final int all, final String sub, final String fid) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.setNext(url, idx, all, sub, fid); }
        });
    }

    /** 这条推送是不是当前这部剧的？网页同时在给刷剧备下一部，串进来会把第 2 集换成别的剧的文件。 */
    private boolean sameDrama(String fid) {
        String cur = feedMode ? feedId : playFid;
        if (cur == null || cur.isEmpty()) cur = feedId;
        // 没有剧 id 的旧推送不能无条件放行：播放器已经有明确剧 id 时，
        // 放过一条空 id 就等于给「搜索 A、后台推 B 的集」开了后门。
        if (fid == null || fid.isEmpty()) return cur == null || cur.isEmpty();
        return cur == null || cur.isEmpty() || cur.equals(fid);
    }

    private void setNext(String url, int idx, int all, String sub, String fid) {
        if (!sameDrama(fid)) {
            plog("setNext drop idx=" + idx + " fid=" + fid + " cur=" + (feedMode ? feedId : playFid));
            return;
        }
        plog("setNext idx=" + idx + " all=" + all + " sub=" + sub);
        if (all > 0) this.total = all;
        // 网页一次会推后面两三集，全都存着：用户连点「下一集」时不用再等解密
        if (idx > this.index) {
            epCache.put(idx, url);
            epCacheSub.put(idx, sub == null ? "" : sub);
            if (epCache.size() > 9) {
                for (Integer k : new java.util.ArrayList<>(epCache.keySet())) {
                    if (k <= this.index) epCache.remove(k);
                }
            }
        }
        // 连滑时用户已经翻到这一格，正在等它：直接开播
        if (idx == epWait) {
            startEp(idx, url, sub);
            return;
        }
        if (idx < this.index) {          // 已经翻过去的集，不用再算「下一集」
            return;
        }
        if (this.index + 1 != idx) return;
        this.nextUrl = url;
        this.nextSub = sub == null ? "" : sub;
        if (pendingNext) {           // 用户正等着看下一集，来地址了马上接
            pendingNext = false;
            advanceInline();
        }
    }

    /** 推荐页：把「当前这部剧」的详情和第 2 集先在后台备好（播完第 1 集直接接着看本剧）。 */
    private void warmFeedEp() {
        if (feedId == null || feedId.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (now - lastFeedWarm < 2500) return;
        lastFeedWarm = now;
        RoomWebActivity.js("window.__vodFeedWarm&&window.__vodFeedWarm('" + feedId + "')");
    }

    /** 播到剩 30 秒就让网页去备下一集；整集不到 30 秒就一开始就备。 */
    private final Runnable tick = new Runnable() {
        public void run() {
            try {
                // 网页里切了「仅 Wi‑Fi」后，正在播的外部流也要停：不能只在起播时判断一次。
                if (!NetPolicy.allowed(VideoActivity.this) && video != null && video.isPlaying()
                        && isRemoteUri(curUri)) {
                    video.pause();
                    if (!netPausedNotice) {
                        netPausedNotice = true;
                        Toast.makeText(VideoActivity.this,
                                "已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi，播放已暂停",
                                Toast.LENGTH_SHORT).show();
                    }
                } else if (NetPolicy.allowed(VideoActivity.this)) {
                    netPausedNotice = false;
                }
                if (hongguo && video != null && video.isPlaying()) {
                    int d = video.getDuration();
                    int p = video.getCurrentPosition();
                    // 一开播就让它把后面两集解出来（同一集只喊一次）。
                    // 之前要等「剩 2 分钟」才预取，一集 2 分半的话中途点「下一集」就得干等十来秒。
                    if (d > 0 && !prefetchFired) {
                        int dur = d / 1000, pos = p / 1000;
                        int trigger, ahead;
                        if (dur < 600) { trigger = 0; ahead = 3; }                 // 短剧：一开播就把后三集备好
                        else if (dur <= 1200) { trigger = 480; ahead = 1; }        // 10~20 分钟：第 8 分钟备下一集
                        else { trigger = Math.max(0, dur - 600); ahead = 1; }      // 20 分钟以上：最后 10 分钟备
                        if (pos >= trigger) {
                            prefetchFired = true;
                            if (feedMode) warmFeedEp();       // 推荐页：先把本剧第 2 集备好
                            else RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch(" + ahead + ")");
                        }
                    }
                    // 保底：下一集地址一直没到就隔几秒再催一次（网页那边可能详情还没拉好，
                    // 第一次喊空了以前就不管了，播完只能现取，等十几秒）
                    boolean wantNext = feedMode || (total <= 0 || index + 1 < total);
                    if (wantNext && nextUrl == null) {
                        long now = System.currentTimeMillis();
                        int left = d > 0 ? (d - p) / 1000 : 999;
                        long gap = left <= 30 ? 2500 : 6000;   // 快播完了催得更勤
                        if (now - lastNextAsk > gap) {
                            lastNextAsk = now;
                            if (feedMode) warmFeedEp();
                            else RoomWebActivity.js("window.__vodNeedNext&&window.__vodNeedNext(" + (index + 1) + ")");
                        }
                    }
                }
                // 顶上的剧名/集数/下一集/倍速跟着进度条的显隐一起走
                boolean cshow = ctl != null && ctl.shown;
                int vis = cshow ? View.VISIBLE : View.GONE;
                if (!portrait) {   // 竖屏壳子里顶栏不参与（信息在下面那块）
                    if (headBox != null && headBox.getVisibility() != vis) headBox.setVisibility(vis);
                    if (barBox != null && barBox.getVisibility() != vis) barBox.setVisibility(vis);
                }
                // 控制条开着的时候，进度/时间跟着走
                if (ctl != null && ctl.shown && !ctl.row.dragging) ctl.sync();
                // 刷剧底部那条细进度条一直跟着播，不用点屏幕也能看到进度
                if (fbBar != null && video != null && fbFoot != null) {
                    int d = video.getDuration();
                    int p = video.getCurrentPosition();
                    fbBar.setP(d > 0 ? (float) p / d : 0f);
                }
                // 竖屏/刷剧里没有系统控制条，倍速面板得让它自己待着，别 400ms 就被收掉
                if (!cshow && !portrait && ratePanel != null && ratePanel.getVisibility() == View.VISIBLE) {
                    ratePanel.setVisibility(View.GONE);
                }
            } catch (Throwable ignored) { }
            long minute = System.currentTimeMillis() / 60000L;
            if (minute != lastStatusMin) {
                lastStatusMin = minute;
                refreshStatusMini();
            }
            hideBars();
            ticker.postDelayed(this, 400);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        NetPolicy.init(this);
        // 点「首页」不要从右边推进来：视频直接出现，和网页里「我的→搜索」一样是硬切。
        // 播放器是从网页/底栏点进来的覆盖层，滑动转场在这里只会显得卡。
        getWindow().setWindowAnimations(0);
        overridePendingTransition(0, 0);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        // 从网页搜索框/播放器搜索框点进来的，键盘常常还挂在屏幕上：进播放器先收掉
        try {
            getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
                    | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        } catch (Throwable ignored) { }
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
        feedKind = "comic".equals(getIntent().getStringExtra("kind")) ? "comic" : "live";
        feedIndex = getIntent().getIntExtra("feedIndex", 0);
        origin = getIntent().getStringExtra("origin") == null ? (feedMode ? "board" : "detail")
                : getIntent().getStringExtra("origin");
        playFid = getIntent().getStringExtra("fid") == null ? "" : getIntent().getStringExtra("fid");
        if (feedMode) { portrait = true; feedUrl = remote == null ? "" : remote; feedId = playFid; }
        plog("open feed=" + feedMode + " url=" + (remote == null ? "null" : (remote.isEmpty() ? "empty" : "len" + remote.length()))
                + " fid=" + playFid + " feedIndex=" + feedIndex + " idx=" + index + "/" + total);
        if (portrait) {
            // 竖屏短剧/竖屏播放页就保持竖屏，不跟系统横屏。
            // 要看横屏走「全屏观看」/「横竖」那条老的全屏播放逻辑，不再单独做横屏版式。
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
        // 刷剧第一屏也要告诉网页「现在在放哪一部」：标记已看、预取下一部、
        // 顺便让它把同系列数据推过来（原生小条要用）。
        ui.postDelayed(new Runnable() {
            public void run() {
                if (feedMode && feedId != null && !feedId.isEmpty()) {
                    notifyFeedShown();
                }
            }
        }, 500);

        FrameLayout root = new FrameLayout(this);
        rootBox = root;
        root.setBackgroundColor(0xFF000000);

        video = new HgPlayerView(this);
        FrameLayout.LayoutParams vLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        vLp.gravity = Gravity.CENTER;
        root.addView(video, vLp);

        // 换剧占位层：地址还没解好时先把封面铺上，滑动手感不被打断
        buildFeedPlaceholder(root);

        // 弹幕层盖在画面上（UI 都在它上面）
        dmView = new DanmakuView(this);
        dmView.setVisibility(View.VISIBLE);
        root.addView(dmView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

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
        titleView.setTextColor(0xFFF5F1E8);
        titleView.setTextSize(12.5f);
        titleView.setSingleLine(true);
        titleView.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleView.setShadowLayer(8, 0, 1, 0xCC000000);
        head.addView(titleView);

        epView = new TextView(this);
        epView.setText("");
        updateEpLabel();
        epView.setTextColor(0xB8F5F1E8);
        epView.setTextSize(10.5f);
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
        // 位置放在画面上部、透明度压低：长按倍速时这颗黑胶囊不能糊在画面正中挡观感
        hint = new TextView(this);
        hint.setTextColor(0xF2FFFFFF);
        hint.setTextSize(13f);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(Ui.dp(this, 16), Ui.dp(this, 8), Ui.dp(this, 16), Ui.dp(this, 8));
        GradientDrawable hb = new GradientDrawable();
        hb.setColor(0x5C000000);
        hb.setCornerRadius(Ui.dp(this, 13));
        hint.setBackground(hb);
        hint.setVisibility(View.GONE);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = Math.round(getResources().getDisplayMetrics().heightPixels * 0.26f);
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
        rateBar.setMax(22);           // 0.5 + 22*0.25 = 6.0
        rateBar.setProgress(2);       // 1.0×
        // 倍速跟人不跟进程：杀过 App 再进来，还是上次调的那一档
        try {
            float saved = getSharedPreferences("dfz", 0).getFloat("vod_rate_v2", LAST_RATE);
            if (saved >= 0.25f && saved <= 6f) LAST_RATE = saved;
            float hsaved = getSharedPreferences("dfz", 0).getFloat("vod_hold_rate", 2f);
            if (hsaved >= 1.2f && hsaved <= 6f) holdRate = hsaved;
        } catch (Throwable ignored) { }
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

        // 竖屏那套：倍速按钮正上方一块小玻璃板，竖轨滑动调速
        rateV = new LinearLayout(this);
        rateV.setOrientation(LinearLayout.VERTICAL);
        rateV.setGravity(Gravity.CENTER_HORIZONTAL);
        rateV.setVisibility(View.GONE);
        GradientDrawable vbg = new GradientDrawable();
        vbg.setOrientation(GradientDrawable.Orientation.TOP_BOTTOM);
        vbg.setColors(new int[]{0xD92E2A24, 0xB3101010});
        vbg.setCornerRadius(Ui.dp(this, 13));
        vbg.setStroke(Ui.dp(this, 1), 0x3DFFFFFF);
        rateV.setBackground(vbg);
        rateV.setPadding(Ui.dp(this, 8), Ui.dp(this, 7), Ui.dp(this, 8), Ui.dp(this, 6));
        rateV.setMinimumWidth(Ui.dp(this, 54));
        rateV.setElevation(Ui.dp(this, 30));

        TextView rateVTitle = new TextView(this);
        rateVTitle.setText("倍速");
        rateVTitle.setTextColor(0x8CFFFFFF);
        rateVTitle.setTextSize(8.5f);
        rateVTitle.setGravity(Gravity.CENTER);
        rateV.addView(rateVTitle);

        rateVVal = new TextView(this);
        rateVVal.setText(fmtRate(rate));
        rateVVal.setTextColor(0xFFF7F2E8);
        rateVVal.setTextSize(14f);
        rateVVal.setGravity(Gravity.CENTER);
        rateVVal.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        rateV.addView(rateVVal);

        rateRail = new RateRailView(this);
        rateRail.setRate(rate);
        LinearLayout.LayoutParams railLp = new LinearLayout.LayoutParams(
                Ui.dp(this, 16), Ui.dp(this, 46));
        railLp.topMargin = Ui.dp(this, 1);
        rateV.addView(rateRail, railLp);

        View rateDivider = new View(this);
        rateDivider.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.7f)));
        divLp.topMargin = Ui.dp(this, 5);
        rateV.addView(rateDivider, divLp);

        rateHoldVal = new TextView(this);
        rateHoldVal.setText("长按 " + fmtRateShort(holdRate) + "×");
        rateHoldVal.setTextColor(0xB8FFFFFF);
        rateHoldVal.setTextSize(9.5f);
        rateHoldVal.setGravity(Gravity.CENTER);
        rateHoldVal.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 1));
        rateV.addView(rateHoldVal);

        TextView rateVHint = new TextView(this);
        rateVHint.setText("上下滑");
        rateVHint.setTextColor(0x73FFFFFF);
        rateVHint.setTextSize(8f);
        rateVHint.setGravity(Gravity.CENTER);
        rateVHint.setPadding(0, Ui.dp(this, 2), 0, 0);
        rateV.addView(rateVHint);

        // 手势统一由 dispatchTouchEvent 的倍速区接管，浮层自身不再抢事件
        rateV.setClickable(false);
        FrameLayout.LayoutParams vLp2 = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp2.gravity = Gravity.TOP | Gravity.END;
        vLp2.topMargin = Ui.dp(this, 200);
        vLp2.rightMargin = Ui.dp(this, 80);
        root.addView(rateV, vLp2);

        if (portrait) {
            // 竖屏统一一套版式：刷剧（发现）和完整剧情只是文案/行为不同，长相完全一致
            buildPlayUi(root, title, blurbIn);
        }

        if (portrait) {           // 竖屏壳子不要那两排横屏按钮，信息都搬到下面那块了
            headBox.setVisibility(View.GONE);
            barBox.setVisibility(View.GONE);
        }

        buildQuickSearch(root);
        setContentView(root);
        refreshPortrait();
        // 从网页搜索框点进来的，键盘常常粘在屏幕上：起播后主动收一次
        ui.postDelayed(new Runnable() {
            public void run() { hideImeNow(); }
        }, 260);
        // 带 qkw 进来的（深链/Agent 调起）直接打开搜索浮层并把词填好搜一遍
        final String qkwSeed = getIntent().getStringExtra("qkw");
        if (qkwSeed != null && !qkwSeed.trim().isEmpty()) {
            ui.postDelayed(new Runnable() {
                public void run() {
                    openQuickSearch();
                    if (qsInput != null) {
                        qsInput.setText(qkwSeed);
                        try { qsInput.setSelection(qsInput.getText().length()); } catch (Throwable ignored) { }
                    }
                    ui.postDelayed(VideoActivity.this::doQuickSearch, 300);
                }
            }, 600);
        }

        // 系统 MediaController 又宽又粗（一条黑色大底 + 大按钮），换成自己画的细控制条
        buildCtl(root);
        // 刷剧页底部三栏：首页 / 搜索 / 我的（完整剧情页不加，点「观看完整短剧」后自然收起）
        if (portrait && feedMode) buildBottomNav(root);
        buildStatusMini(root);

        video.setOnPreparedListener(player -> {
            plog("prepared");
            markPlayStart();   // 真正出画面的时刻，用于判断「起播即报错」要不要闭嘴
            player.setLooping(false);
            vw = player.getVideoWidth();
            vh = player.getVideoHeight();
            try { player.setVideoScalingMode(android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT); } catch (Exception ignored) { }
            // 横屏剧自动横过来，竖屏短剧保持竖屏（用户手动转过就不再干预）
            if (!rotated && !portrait && vw > 0 && vh > 0) {
                boolean landNow = getResources().getConfiguration().orientation
                        == Configuration.ORIENTATION_LANDSCAPE;
                if (vw > vh && !landNow) {
                    if (rateV != null) rateV.setVisibility(View.GONE);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                } else if (vw < vh && landNow) {
                    setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                }
            }
            fit();
            watchAspect();
            if (prepareWatch != null) ui.removeCallbacks(prepareWatch);
            // 竖屏全屏里翻到横屏片：自动切成横屏全屏，别横着塞满一屏裁掉一半
            if (bareFull && vw > 0 && vh > 0 && vw >= vh) {
                exitFullBare();
                toLandscape();
            }
            errCount = 0;
            video.start();
            // 换集淡入：新画面真出来了再淡回来（以前盲等 220ms，prepare 慢了就黑一下）
            // 不管走没走过占位，prepare 到手就把画面拉回 1.0；否则换集/回到上一集
            // 偶尔会「声音在放、画面全黑」，再划一下才恢复。
            boolean wasFading = fadeInPending;
            fadeInPending = false;
            if (wasFading || video.getAlpha() < 0.99f) {
                video.animate().cancel();
                video.animate().alpha(1f).setDuration(wasFading ? 220 : 120).start();
            }
            if (rate != 1f) setRate(rate);   // 换集后倍速要跟过来
            // 真画面出来了，占位封面才收（先淡出，别让中间闪黑）
            hideFeedPlaceholder();
            // 进度条默认静默：起播/换集都不主动弹，只有用户单击才叫出来
            ui.postDelayed(() -> { if (ctl != null) ctl.hideNow(); }, 700);
            // 顺手把这一集的红果弹幕拉下来（网页那边按 30 秒窗口翻页拉全，缓存按集）
            if ((hongguo || feedMode) && dmOn) {
                int d0 = 0;
                try { d0 = player.getDuration(); } catch (Throwable ignored) { }
                final int dmDur = d0;
                dmView.postDelayed(() -> RoomWebActivity.js(
                        "window.__vodDanmakuAt&&window.__vodDanmakuAt(" + index + "," + dmDur + ")"), 300);
            }
        });
        video.setOnCompletionListener(player -> {
            plog("completion");
            if (feedMode) {
                // 第 1 集看完 = 想看这部剧：转完整剧情接着放第 2 集，不再滑去下一部
                plog("completion feed -> 继续本剧");
                // 先把第 2 集接上（播放器/surface 都不动，最省事最快），
                // 再切成完整剧情的界面。反过来先切界面会重排布局，
                // 新播放器容易卡在 prepare 上十几秒不动。
                if (nextUrl != null) advanceInline();
                else goNext();
                ui.postDelayed(new Runnable() {
                    public void run() { if (!isFinishing() && feedMode) enterFullPlay(); }
                }, 420);
                return;
            }
            if (hongguo && nextUrl != null) {
                advanceInline();
                return;
            }
            if (hongguo && index + 1 < total) {
                goNext();   // 没预取到就退回「让网页重开」的老路
                return;
            }
            // 最后一集也放完了：这部剧算看完，告诉网页把它的推荐权重压到最低
            if (hongguo && total > 0) {
                plog("feed finished " + feedId);
                RoomWebActivity.js("window.__vodFeedFinished&&window.__vodFeedFinished('"
                        + (feedId == null ? "" : feedId) + "')");
            }
            Toast.makeText(this, "放完了", Toast.LENGTH_SHORT).show();
            finish();
        });
        video.setOnErrorListener((player, what, extra) -> {
            plog("error " + what + "/" + extra);
            // 系统解码器偶发自己挂掉（logcat 里是 media.extractor died / error 100,1），
            // 同一个文件重开一次基本就好。红果集更不该丢给系统播放器：用户要的是
            // 直接接着看，不是「用哪个播放器」的对话框。
            // 连滑时上一条源会被下一条顶掉，MediaPlayer 会补一个 error 上来；
            // 1.2 秒内刚换过源就当成噪音，不要把正在播的这条也关掉。
            if (System.currentTimeMillis() - lastSetUriAt < 1200 && errCount == 0) return true;
            if (feedMode && errCount >= 1) {
                // 刷剧这一部放不了（文件被清理/片源过期）：退回占位页，让网页重解这一格，
                // 不要在同一个坏地址上反复重连。
                errCount = 0;
                FeedCard c = feedCards.get(feedIndex);
                if (c == null) {
                    c = new FeedCard();
                    c.id = feedId;
                    c.title = pTitle == null ? "" : pTitle.getText().toString();
                    feedCards.put(feedIndex, c);
                }
                c.url = "";
                awaitingFeed = feedIndex;
                showFeedPlaceholder(c);
                RoomWebActivity.js("window.__vodFeedRetry&&window.__vodFeedRetry(" + feedIndex + ")");
                return true;
            }
            if (errCount < 3 && curUri != null) {
                errCount++;
                // 冷启动刚起播就报错是「还没准备好」，重连是自动的，别拿提示吓人；
                // 真正播了几秒之后才卡，才值得说一句。
                boolean coldBlip = errCount == 1 && playStartedAt > 0
                        && System.currentTimeMillis() - playStartedAt < 3500;
                showHint(errCount == 1 ? "这集卡了一下，正在重连…" : "换一条线路重试…");
                if (coldBlip) hideHintNow();
                hideHintSoon();
                // 第 2 次起不再死磕同一个文件：让网页重新解一份（片源过期/串剧都会走到这）
                if (errCount >= 2 && hongguo) {
                    RoomWebActivity.js("window.__vodRetryCur&&window.__vodRetryCur(" + index + ")");
                }
                ui.postDelayed(new Runnable() {
                    public void run() {
                        try {
                            fadeInPending = false;
                            video.setAlpha(1f);
                            playSrc(curUri);
                            video.start();
                            watchPrepare();
                        } catch (Throwable ignored) { }
                    }
                }, errCount == 1 ? 900 : 1600);
                return true;
            }
            if (hongguo) {
                // 不在第 3 次出错时把播放器关掉：留在本集，给「重试 / 下一集」两个明确出口。
                // 用户会记得自己看到第几集，直接 finish() 等于把人赶回列表，体验更差。
                showEpError(index, "连续重连都没有成功");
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
            playSrc(u);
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
        if (dmView != null) dmView.clearAll();
        plog("advanceInline start");
        final boolean wasShowing = ctl != null && ctl.shown;
        index = index + 1;
        for (Integer k : new java.util.ArrayList<>(epCache.keySet())) if (k <= index) epCache.remove(k);
        prevUrl = null; prevSub = "";
        updateEpLabel();
        refreshBar();
        refreshFeedMeta();
        try {
            curUri = Uri.parse(u);
            errCount = 0;
            // 换源瞬间旧帧还在，先淡掉；等新画面 prepared 再淡回来（见 onPrepared）
            video.animate().cancel();
            video.setAlpha(0f);
            fadeInPending = true;
            vw = 0; vh = 0;          // 上一集的尺寸不能拿来排这一集
            playSrc(curUri);
            video.start();
            fit();
            watchAspect();
            watchPrepare();
        } catch (Throwable e) {
            RoomWebActivity.js("window.__vodNext&&window.__vodNext()");
            finish();
            return;
        }
        // 缓存里已经备好的「再下一集」直接顶上来
        if (nextUrl == null) {
            String cached = epCache.get(index + 1);
            if (cached != null) {
                nextUrl = cached;
                nextSub = epCacheSub.get(index + 1);
                epCache.remove(index + 1);
            }
        }
        // 页码同步回网页（它会按新页码去备再下一集），顺手立刻催一次预取
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
        prefetchFired = true;
        warmPrev();
        quietController(wasShowing);
        hideHintSoon();          // 「正在准备下一集」这类提示，换好了就收
    }

    /** 换集后控制条立刻收起来，别一闪一闪。 */
    private void quietController(final boolean wasShowing) {
        Runnable hide = () -> { if (ctl != null) ctl.hideNow(); };
        ui.postDelayed(hide, 120);
        ui.postDelayed(hide, 600);
    }

    /** 下一集：地址已经备好就原地换，画面不闪；没备好就让网页现取，取到再原地换。 */
    private void goNext() {
        // 刷剧（发现）模式：一屏一部，上滑直接换下一部的第 1 集；
        // 想追某部剧的后续集，点「详情」进剧集页再播，那边才是上滑换集。
        if (feedMode) { goNextFeed(); return; }
        plog("goNext");
        if (!hongguo) { finish(); return; }
        if (total > 0 && index + 1 >= total) { openList(); return; }
        if (nextUrl == null) {
            String cached = epCache.get(index + 1);
            if (cached != null) {
                nextUrl = cached;
                nextSub = epCacheSub.get(index + 1);
                epCache.remove(index + 1);
            }
        }
        // 没备好也照样翻页：占位一下，地址到了自动接上（连滑好几集也不卡）
        epSkipTo(index + 1);
    }

    /** 上一集：同样原地换，不闪回网页。 */
    private void goPrev() {
        // 刷剧（发现）模式：下滑回上一部（第 1 集）
        if (feedMode) { goPrevFeed(); return; }
        plog("goPrev");
        if (!hongguo) { finish(); return; }
        if (prevUrl != null) { inlinePrev(); return; }
        epSkipTo(index - 1);
    }

    /** 换集占位：页码立刻翻过去，画面等地址到了再起——手感优先，绝不弹回原集。 */
    private void epSkipTo(final int target) {
        if (target < 0) { bounceBack(); return; }
        if (total > 0 && target >= total) { openList(); return; }
        String cached = epCache.get(target);
        String cachedSub = epCacheSub.get(target);
        epCache.remove(target);
        index = target;
        nextUrl = null; nextSub = "";
        prevUrl = null; prevSub = "";
        prefetchFired = false;
        if (dmView != null) dmView.clearAll();
        updateEpLabel();
        refreshBar();
        refreshFeedMeta();
        final boolean wasShowing = ctl != null && ctl.shown;
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        if (cached != null) {
            startEp(target, cached, cachedSub);
            RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
        } else {
            epWait = target;
            epWaitTries = 0;
            video.pause();
            video.animate().cancel();
            video.setAlpha(0f);
            video.setTranslationY(0);
            showEpPlaceholder(target);
            RoomWebActivity.js("window.__vodNeedNext&&window.__vodNeedNext(" + target + ")");
            RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
            ui.removeCallbacks(epWaitTimeout);
            ui.postDelayed(epWaitTimeout, 1800);
        }
        quietController(wasShowing);
        hideHintSoon();
    }

    private void showEpPlaceholder(int ep) {
        if (phBox == null) return;
        phTitle.setText("第 " + (ep + 1) + " 集");
        phTip.setText("正在接入…");
        setPhActions(false, false);
        if (phCover != null) { phCover.setImageDrawable(null); phCover.setAlpha(0.20f); }
        if (rootBox != null && phBox.getParent() == rootBox) {
            rootBox.removeView(phBox);
            rootBox.addView(phBox, rootBox.getChildCount(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        phBox.setAlpha(0f);
        phBox.setVisibility(View.VISIBLE);
        phBox.animate().alpha(1f).setDuration(90).start();
    }

    private TextView phButton(String label, int bg) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextColor(0xFFF7F2E8);
        t.setTextSize(13f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 22), 0, Ui.dp(this, 22), 0);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setColor(bg);
        g.setCornerRadius(Ui.dp(this, 19));
        t.setBackground(g);
        return t;
    }

    private void setPhActions(boolean show, boolean hasNext) {
        if (phActions == null) return;
        phActions.setVisibility(show ? View.VISIBLE : View.GONE);
        if (phNext != null) phNext.setVisibility(hasNext ? View.VISIBLE : View.GONE);
    }

    /** 本集彻底接不上：留在这一集，给「重试 / 手动下一集」，绝不自己跳。 */
    private void showEpError(int ep, String why) {
        if (isFinishing() || phBox == null) return;
        ui.removeCallbacks(epWaitTimeout);
        epWait = ep;
        epWaitTries = EP_TRIES_MAX;
        showEpPlaceholder(ep);
        phTip.setText("第 " + (ep + 1) + " 集暂时接不上\n"
                + (why == null ? "" : why + "。") + "可以点「重试本集」再换一条线路");
        setPhActions(true, ep + 1 < total);
        plog("ep error panel ep=" + ep);
    }

    /** 直接开播某一集（地址刚到手）。 */
    private void startEp(final int ep, final String u, final String sub) {
        epWait = -1;
        ui.removeCallbacks(epWaitTimeout);
        index = ep;
        lastSetUriAt = System.currentTimeMillis();
        errCount = 0;
        try {
            curUri = Uri.parse(u);
            video.animate().cancel();
            video.setAlpha(0f);
            fadeInPending = true;
            vw = 0; vh = 0;
            playSrc(curUri);
            video.start();
            fit();
            watchAspect();
            watchPrepare();
        } catch (Throwable e) {
            showHint("这一集打不开，稍后再试");
            hideHintSoon();
            return;
        }
        updateEpLabel();
        refreshBar();
        refreshFeedMeta();
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
    }

    private void inlinePrev() {
        String u = prevUrl;
        String sub = prevSub;
        prevUrl = null; prevSub = "";
        if (u == null || index <= 0) { finish(); return; }
        plog("inlinePrev start");
        final boolean wasShowing = ctl != null && ctl.shown;
        prefetchFired = false;
        index = index - 1;
        nextUrl = null; nextSub = "";
        updateEpLabel();
        refreshBar();
        try {
            curUri = Uri.parse(u);
            errCount = 0;
            video.setAlpha(0f);
            fadeInPending = true;
            playSrc(curUri);
            video.start();
        } catch (Throwable e) {
            RoomWebActivity.js("window.__vodPrev&&window.__vodPrev()");
            finish();
            return;
        }
        RoomWebActivity.js("window.__vodNativeAdvance&&window.__vodNativeAdvance(" + index + ")");
        RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch()");
        prefetchFired = true;
        warmPrev();
        quietController(wasShowing);
        hideHintSoon();
    }

    /** 网页把「当前这一集」重新解好的地址送来（卡住/出错时用），原地换上去接着放。 */
    static void pushCur(final String url, final int idx, final String fid) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() {
            public void run() {
                if (!a.sameDrama(fid) || idx != a.index) return;
                a.plog("setCur idx=" + idx + " 换新地址");
                a.epWait = -1;
                a.epWaitTries = 0;
                a.ui.removeCallbacks(a.epWaitTimeout);
                a.setPhActions(false, false);
                a.hideFeedPlaceholder();
                try {
                    int pos = 0;
                    try { pos = a.video.getCurrentPosition(); } catch (Throwable ignored) { }
                    a.curUri = Uri.parse(url);
                    a.errCount = 0;
                    a.video.setVideoURI(a.curUri);
                    a.video.start();
                    final int seek = pos;
                    a.ui.postDelayed(new Runnable() {
                        public void run() {
                            try { if (seek > 1500) a.video.seekTo(seek); } catch (Throwable ignored) { }
                        }
                    }, 700);
                    a.watchPrepare();
                } catch (Throwable ignored) { }
            }
        });
    }

    /** 起播/换集后盯着：十几秒还没放出画面就催网页重解一份，别一直卡着黑屏。 */
    private void watchPrepare() {
        if (prepareWatch != null) ui.removeCallbacks(prepareWatch);
        final int forIndex = index;
        final String forUrl = curUri == null ? "" : curUri.toString();
        prepareWatch = new Runnable() {
            public void run() {
                if (isFinishing() || index != forIndex) return;
                if (curUri == null || !forUrl.equals(curUri.toString())) return;
                boolean ok = false;
                try { ok = video.isPlaying() || video.getCurrentPosition() > 400; } catch (Throwable ignored) { }
                if (ok) return;
                // 第一段：先白捡一次 start()（有时只是漏了起播），别急着重新下载
                plog("prepare watchdog 轻推 idx=" + index);
                try { video.start(); } catch (Throwable ignored) { }
                ui.postDelayed(new Runnable() {
                    public void run() {
                        if (isFinishing() || index != forIndex) return;
                        if (curUri == null || !forUrl.equals(curUri.toString())) return;
                        boolean ok2 = false;
                        try { ok2 = video.isPlaying() || video.getCurrentPosition() > 400; } catch (Throwable ignored) { }
                        if (ok2) return;
                        plog("prepare watchdog 卡住 idx=" + index);
                        showHint("这集没接上，正在重新取…");
                        hideHintSoon();
                        if (hongguo && (phActions == null || phActions.getVisibility() != View.VISIBLE)) {
                            // 不是只催一次就完：把本集的换线重试循环挂上，直到出画面或用户自己换集
                            if (phBox != null && phBox.getVisibility() != View.VISIBLE) {
                                showEpPlaceholder(index);
                            }
                            if (phTip != null) phTip.setText("这集没接上，正在换线路重连…");
                            setPhActions(false, false);
                            epWait = index;
                            epWaitTries = 1;
                            RoomWebActivity.js("window.__vodRetryCur&&window.__vodRetryCur(" + index + ",1)");
                            ui.removeCallbacks(epWaitTimeout);
                            ui.postDelayed(epWaitTimeout, 5000);
                        }
                    }
                }, 1200);
            }
        };
        // 正常换集 0.2~0.3 秒就 prepared，2.5 秒还没动就是真卡了；
        // 以前等 12 秒，用户看到的就是「第二集半天不出来」
        ui.postDelayed(prepareWatch, 2500);
    }

    /** 把当前集、上一集、下一集和已备好的后续集全部钉住，别让缓存清理把它们删了。 */
    private void pinLive() {
        java.util.ArrayList<String> us = new java.util.ArrayList<>();
        if (curUri != null) us.add(curUri.toString());
        if (nextUrl != null) us.add(nextUrl);
        if (prevUrl != null) us.add(prevUrl);
        us.addAll(epCache.values());
        if (feedUrl != null) us.add(feedUrl);
        if (feedNextUrl != null) us.add(feedNextUrl);
        if (feedNext2Url != null) us.add(feedNext2Url);
        HgStream.pin(us);
    }

    static void pushPrev(final String url, final int idx, final int all, final String sub, final String fid) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.setPrev(url, idx, all, sub, fid); }
        });
    }

    private void setPrev(String url, int idx, int all, String sub, String fid) {
        if (!sameDrama(fid)) { plog("setPrev drop fid=" + fid); return; }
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
        pinLive();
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
        // 弹幕开关改到下面的进度控制条里，跟着进度条一起出现/变淡，不再挤在右上角按钮排
        // 全屏里这枚以前叫「关闭」直接 finish：用户只想退出全屏，结果整个播放器被关掉，
        // 回到网页「放映室」列表、这一部也停了。改成退出全屏回竖屏播放页，画面接着放。
        barBox.addView(pill("退出全屏", v -> toPortrait()));
        // 剧名给右侧按钮让位：「上一集/下一集/横竖/倍速/关闭」排开有多宽，
        // 左边标题就最多能占到哪，否则长剧名会钻到按钮底下。
        if (headBox != null) {
            barBox.post(new Runnable() {
                public void run() {
                    try {
                        ViewGroup.LayoutParams raw = headBox.getLayoutParams();
                        if (!(raw instanceof FrameLayout.LayoutParams)) return;
                        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) raw;
                        int need = barBox.getWidth() + Ui.dp(VideoActivity.this, 26);
                        if (lp.rightMargin != need) {
                            lp.rightMargin = need;
                            headBox.setLayoutParams(lp);
                        }
                    } catch (Throwable ignored) { }
                }
            });
        }
        refreshPortrait();
    }

    /** 竖屏那块：剧名/集数/上一集/下一集/横屏观看/倍速/关闭 */
    private void refreshPortrait() {
        refreshFeedMeta();
    }

    /* ───────── 刷剧竖屏版式（照红果/抖音那种单列做的） ───────── */

    /** 刷剧页底部导航：奶油底三栏，和网页里那套一致。 */
    private void buildBottomNav(FrameLayout root) {
        LinearLayout wrap = new LinearLayout(this);
        bottomNav = wrap;
        bottomNavBox = wrap;
        wrap.setOrientation(LinearLayout.VERTICAL);
        // Android 10 的强制深色会把浅色底自动压暗，这里必须是真正的奶油白
        if (Build.VERSION.SDK_INT >= 29) wrap.setForceDarkAllowed(false);
        wrap.setBackgroundColor(0xFFFFFDF9);

        View line = new View(this);
        line.setBackgroundColor(0x1A1B1813);
        wrap.addView(line, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.7f))));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        wrap.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 58)));

        String[] labels = {"推荐", "搜索", "我的"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setLayoutParams(new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            NavIcon icon = new NavIcon(this, i);
            icon.setColor(i == 0 ? 0xFFD9642F : 0xFF6F685C);
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    Ui.dp(this, 22), Ui.dp(this, 22));
            item.addView(icon, ilp);

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(10.5f);
            lb.setGravity(Gravity.CENTER);
            lb.setTextColor(i == 0 ? 0xFFD9642F : 0xFF6F685C);
            lb.setPadding(0, Ui.dp(this, 2), 0, 0);
            item.addView(lb);

            item.setOnClickListener(v -> onBottomNav(idx));
            row.addView(item);
        }

        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM;
        root.addView(wrap, lp);
    }

    private void onBottomNav(int idx) {
        if (idx == 0) {
            // 已经在刷剧首页：不动，避免点一下又重开
            if (feedMode) return;
            RoomWebActivity.js("window.__dfzHomeStart&&window.__dfzHomeStart()");
            finish();
        } else if (idx == 1) {
            // 底栏「搜索」= 全源搜索（红果 + 其他线路）；右上角那颗「搜索」仍然只搜红果
            finish();
            RoomWebActivity.js("window.__vodAllSearch&&window.__vodAllSearch()");
        } else {
            finish();
            RoomWebActivity.js("window.__vodMine&&window.__vodMine()");
        }
    }

    /** 推荐/搜索/我的 三枚线性图标，和网页底栏的描边风格对齐。 */
    private class NavIcon extends View {
        private final int kind;
        private int color = 0xFF6F685C;

        NavIcon(android.content.Context c, int kind) {
            super(c);
            this.kind = kind;
            setLayerType(View.LAYER_TYPE_SOFTWARE, null);
        }

        void setColor(int c) { color = c; invalidate(); }

        @Override protected void onDraw(Canvas cv) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Ui.dp(getContext(), 1.6f));
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(color);

            float w = getWidth(), h = getHeight();
            float cx = w / 2f, cy = h / 2f;
            float u = Math.min(w, h) / 22f;   // 以 22dp 为设计尺寸
            if (kind == 0) {
                // 推荐：一枚火苗（和网页底栏那枚一致，不再画「首页」的电视框）
                Path f = new Path();
                f.moveTo(cx, cy - 8.4f * u);
                f.cubicTo(cx + 5.2f * u, cy - 4.2f * u, cx + 2.4f * u, cy - 2.2f * u,
                        cx + 1.6f * u, cy - 0.6f * u);
                f.cubicTo(cx + 1.4f * u, cy + 0.4f * u, cx + 1.8f * u, cy + 1.2f * u,
                        cx + 2.2f * u, cy + 1.8f * u);
                f.cubicTo(cx + 1.2f * u, cy + 1.4f * u, cx + 0.6f * u, cy + 0.6f * u,
                        cx + 0.5f * u, cy - 0.2f * u);
                f.cubicTo(cx + 0.4f * u, cy + 0.9f * u, cx + 0.8f * u, cy + 1.6f * u,
                        cx + 1.2f * u, cy + 2.2f * u);
                f.cubicTo(cx - 0.4f * u, cy + 1.8f * u, cx - 3.4f * u, cy + 0.2f * u,
                        cx - 3.4f * u, cy - 2.2f * u);
                f.cubicTo(cx - 3.4f * u, cy - 4.4f * u, cx - 1.6f * u, cy - 5.6f * u, cx, cy - 8.4f * u);
                f.close();
                p.setStyle(Paint.Style.FILL);
                cv.drawPath(f, p);
            } else if (kind == 1) {
                cv.drawCircle(cx - 1.4f * u, cy - 1.4f * u, 5.6f * u, p);
                cv.drawLine(cx + 3f * u, cy + 3f * u, cx + 7.6f * u, cy + 7.6f * u, p);
            } else {
                cv.drawCircle(cx, cy - 3.2f * u, 3.4f * u, p);
                RectF r = new RectF(cx - 7f * u, cy + 1f * u, cx + 7f * u, cy + 12f * u);
                cv.drawArc(r, 200, 140, false, p);
            }
        }
    }

    private void buildPlayUi(FrameLayout root, String title, String blurbIn) {
        final int side = Ui.dp(this, 16);

        // ── 顶栏：‹ 客厅 ｜ 推荐 ｜ ✕
        // 「客厅」摆在「推荐」左边（用户指定位置）。原来的 ☰ 是打开剧集，
        // 而右侧动作栏本来就有「剧集」，重复了，换成回客厅更有用。
        fbTop = new LinearLayout(this);
        fbTop.setOrientation(LinearLayout.HORIZONTAL);
        fbTop.setGravity(Gravity.CENTER_VERTICAL);
        fbTop.setPadding(side - Ui.dp(this, 4), 0, side - Ui.dp(this, 8), 0);

        TextView menu = new TextView(this);
        menu.setText(epMode ? "‹ 推荐" : "‹ 客厅");
        menu.setTextSize(13f);
        menu.setTextColor(0xFFF7F2E8);
        menu.setGravity(Gravity.CENTER);
        menu.setPadding(Ui.dp(this, 11), Ui.dp(this, 6), Ui.dp(this, 11), Ui.dp(this, 6));
        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(0x59000000);
        hbg.setCornerRadius(Ui.dp(this, 16));
        hbg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        menu.setBackground(hbg);
        menu.setOnClickListener(v -> {
            if (epMode) {
                // 看全集时回推荐：先退播放器，再让网页回到推荐流，不再落回客厅首页
                RoomWebActivity.js("try{window.__dfzHomeStart&&window.__dfzHomeStart()}catch(e){}");
                finish();
                return;
            }
            // 回客厅：先退播放器，再让网页切回客厅那间房
            RoomWebActivity.js("try{location.href='https://app.local/'}catch(e){}");
            finish();
        });
        fbMenu = menu;
        fbTop.addView(menu);

        // 「漫剧 / 真人剧」贴在「推荐」左边：刷剧时一眼能看出这是哪一类，
        // 点一下就地换类（换类要重排队列，交给网页做完再重新起播）。
        kindLive = kindChip("真人剧", "live");
        kindComic = kindChip("漫剧 · 暂无", "comic");
        LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 28));
        klp.leftMargin = Ui.dp(this, 8);
        // 红果接口没有可靠的「漫剧」字段，按用户要求先撤掉真人剧/漫剧分类入口。
        // 两个 chip 仍保留对象供状态刷新，但不挂到顶栏，避免出现「漫剧·暂无」的死入口。
        kindLive.setVisibility(View.GONE);
        kindComic.setVisibility(View.GONE);
        paintKindChips();

        // 中间这块：刷剧时是「推荐」这个位置标识（底下压一条橙色短横），
        // 进了完整剧情就换成剧名，跟着一起居中，不用另起一套顶栏
        FrameLayout tab = new FrameLayout(this);
        TextView tabTx = new TextView(this);
        tabTx.setText(feedMode ? "推荐" : (title == null ? "" : title));
        tabTx.setTextSize(feedMode ? 16.5f : 15f);
        tabTx.setTextColor(0xFFFFFFFF);
        tabTx.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tabTx.setShadowLayer(8, 0, 1, 0x99000000);
        tabTx.setGravity(Gravity.CENTER);
        tabTx.setSingleLine(true);
        tabTx.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tabTx.setMaxWidth(Ui.dp(this, 210));
        fbTabText = tabTx;
        FrameLayout.LayoutParams txLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        txLp.gravity = Gravity.CENTER_HORIZONTAL;
        tab.addView(tabTx, txLp);
        View tabLine = new View(this);
        GradientDrawable lbg = new GradientDrawable();
        lbg.setColor(0xFFFF7A45);
        lbg.setCornerRadius(Ui.dp(this, 2));
        tabLine.setBackground(lbg);
        FrameLayout.LayoutParams tllp = new FrameLayout.LayoutParams(Ui.dp(this, 20), Ui.dp(this, 3));
        tllp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        tab.addView(tabLine, tllp);
        // 刷剧那版给「推荐」留 56dp，字不会被裁；完整剧情里让剧名自己撑开
        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(
                feedMode ? Ui.dp(this, 56) : ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        tabLp.leftMargin = Ui.dp(this, 12);
        tabLp.rightMargin = Ui.dp(this, 12);
        fbTabBox = tab;
        fbTop.addView(tab, tabLp);

        fbTop.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));

        // 右上角「搜索」：回网页打开搜片那套（原来这里是「我的」，换成搜索更好用）
        TextView mineBtn = new TextView(this);
        mineBtn.setText("搜索");
        mineBtn.setTextSize(13f);
        mineBtn.setGravity(Gravity.CENTER);
        mineBtn.setTextColor(0xFFF7F2E8);
        mineBtn.setPadding(Ui.dp(this, 12), 0, Ui.dp(this, 12), 0);
        GradientDrawable mbg = new GradientDrawable();
        mbg.setColor(0x59000000);
        mbg.setCornerRadius(Ui.dp(this, 16));
        mbg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
        mineBtn.setBackground(mbg);
        mineBtn.setOnClickListener(v -> openQuickSearch());
        fbMine = mineBtn;
        // 顶部「搜索」在任何一屏都留着：刷剧页也要能直接从这儿搜，
        // 不用先退回去再找搜索。
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        mlp.rightMargin = Ui.dp(this, 10);
        fbTop.addView(mineBtn, mlp);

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
        // 右侧「评论」改成「弹幕」开关：点一下开、再点一下关；长按仍能翻这集的弹幕列表
        LinearLayout dmBlk = railBlock("弹", dmOn ? "弹幕 开" : "弹幕 关", 19f, v -> toggleDanmaku());
        fbDmIcon = (TextView) dmBlk.getTag();
        fbDmLabel = (TextView) dmBlk.getChildAt(1);
        dmBlk.setOnLongClickListener(v -> { openComments(); return true; });
        railAdd(fbRail, dmBlk, 14);
        railAdd(fbRail, railBlock("▤", "剧集", 22f, v -> openList()), 14);
        LinearLayout rateBlk = railBlock(fmtRateShort(rate), "倍速", 12f, v -> toggleRatePanel());
        railRateBlk = rateBlk;
        fbRateIcon = (TextView) rateBlk.getTag();
        fbRateLabel = (TextView) rateBlk.getChildAt(1);
        railAdd(fbRail, rateBlk, 14);
        LinearLayout nope = railBlock(feedMode ? "✕" : "»",
                feedMode ? "不感兴趣" : "下一集", 20f, v -> {
                    if (feedMode) feedNope();
                    else goNext();
                });
        fbNextIcon = (TextView) nope.getTag();
        fbNextLabel = (TextView) nope.getChildAt(1);
        railAdd(fbRail, nope, 14);

        FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.gravity = Gravity.BOTTOM | Gravity.END;
        rlp.rightMargin = Ui.dp(this, 8);
        rlp.bottomMargin = Ui.dp(this, 200);   // 等底下那块量完再按实际高度校正
        root.addView(fbRail, rlp);

        dmOn = getSharedPreferences("dfz", 0).getBoolean("dmOn", true);
        syncDmButtons();

        // ── 底部：全屏观看 / 标题 / 标签 / 简介 / 整剧入口 / 细进度条
        fbBottom = new LinearLayout(this);
        fbBottom.setOrientation(LinearLayout.VERTICAL);
        // 下面那 58dp 是旧版「给三栏让位」留下的，现在贴底靠 placeBottomStack 算，
        // 再叠一层就把标题/简介顶得太高，离底部入口老远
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
        full.setOnClickListener(v -> toFullscreen());
        fbFull = full;
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.CENTER_HORIZONTAL;
        flp.topMargin = Ui.dp(this, 12);
        fbBottom.addView(full, flp);

        // 剧名上方：红果同款「系列剧 · 已上线N季｜共X万人在追」小条
        fbSeriesBar = new LinearLayout(this);
        fbSeriesBar.setOrientation(LinearLayout.HORIZONTAL);
        fbSeriesBar.setGravity(Gravity.CENTER_VERTICAL);
        fbSeriesBar.setPadding(Ui.dp(this, 8), Ui.dp(this, 5),
                Ui.dp(this, 8), Ui.dp(this, 5));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(0xFF2A2620);
        sbg.setCornerRadius(Ui.dp(this, 8));
        sbg.setStroke(Ui.dp(this, 1), 0x1FFFFFFF);
        fbSeriesBar.setBackground(sbg);
        fbSeriesBar.setVisibility(View.GONE);
        fbSeriesBar.setOnClickListener(v -> openSeriesSheet());

        TextView sbIcon = new TextView(this);
        sbIcon.setText("剧");
        sbIcon.setTextSize(9.5f);
        sbIcon.setTextColor(0xFFFFFFFF);
        sbIcon.setGravity(Gravity.CENTER);
        GradientDrawable sig = new GradientDrawable();
        sig.setColor(0xFFE8590C);
        sig.setCornerRadius(Ui.dp(this, 4));
        sbIcon.setBackground(sig);
        fbSeriesBar.addView(sbIcon, new LinearLayout.LayoutParams(
                Ui.dp(this, 24), Ui.dp(this, 16)));
        sbIcon.setOnClickListener(v -> openSeriesSheet());

        fbSeriesText = new TextView(this);
        fbSeriesText.setTextSize(12f);
        fbSeriesText.setTextColor(0xFFF5F1E8);
        fbSeriesText.setSingleLine(true);
        fbSeriesText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        fbSeriesText.setMaxWidth(Ui.dp(this, 260));
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stlp.leftMargin = Ui.dp(this, 6);
        fbSeriesBar.addView(fbSeriesText, stlp);
        fbSeriesText.setOnClickListener(v -> openSeriesSheet());

        TextView sbArrow = new TextView(this);
        sbArrow.setText("›");
        sbArrow.setTextSize(14f);
        sbArrow.setTextColor(0xFFB5AC9C);
        LinearLayout.LayoutParams salp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        salp.leftMargin = Ui.dp(this, 3);
        fbSeriesBar.addView(sbArrow, salp);
        sbArrow.setOnClickListener(v -> openSeriesSheet());

        LinearLayout.LayoutParams sblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sblp.topMargin = Ui.dp(this, 7);
        fbBottom.addView(fbSeriesBar, sblp);

        LinearLayout tRow = new LinearLayout(this);
        tRow.setOrientation(LinearLayout.HORIZONTAL);
        tRow.setGravity(Gravity.CENTER_VERTICAL);
        pTitle = new TextView(this);
        pTitle.setText(title == null ? "" : title);
        pTitle.setTextColor(0xFFFCF8F0);
        pTitle.setTextSize(15.5f);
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
        tRow.setOnClickListener(v -> openList());
        fbTitleRow = tRow;
        LinearLayout.LayoutParams trlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trlp.topMargin = Ui.dp(this, 8);
        trlp.rightMargin = Ui.dp(this, 74);   // 右边给动作栏让出一列，别让字压到图标底下
        fbBottom.addView(tRow, trlp);

        fbTags = new LinearLayout(this);
        fbTags.setOrientation(LinearLayout.HORIZONTAL);
        fbEpChip = chip("第 1 集");
        fbSumChip = chip("短剧");
        fbTags.addView(fbEpChip);
        fbTags.addView(fbSumChip);
        fbDirChip = chip(feedMode ? "上滑换剧" : "上滑换集");
        fbTags.addView(fbDirChip);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tagLp.topMargin = Ui.dp(this, 6);
        tagLp.rightMargin = Ui.dp(this, 74);
        fbBottom.addView(fbTags, tagLp);

        pBlurb = new TextView(this);
        pBlurb.setTextColor(0xB3F2ECE2);
        pBlurb.setTextSize(11.5f);
        pBlurb.setLineSpacing(Ui.dp(this, 1), 1f);
        pBlurb.setText(blurbIn == null ? "" : blurbIn);
        if (blurbIn == null || blurbIn.trim().isEmpty()) pBlurb.setVisibility(View.GONE);
        pBlurb.setMaxLines(2);
        pBlurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 6);
        blp.rightMargin = Ui.dp(this, 92);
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
        syncExpand();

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
        fbEntry.setOnClickListener(v -> {
            if (feedMode) enterFullPlay();
            else if (total > 0 && index + 1 >= total) openList();
            else goNext();
        });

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
        blpp.gravity = Gravity.BOTTOM;
        blpp.bottomMargin = Ui.dp(this, feedMode ? 112 : 64);
        // 底部整叠（信息块+入口+三栏）压一层渐变，画面满屏时字才看得清
        fbScrim = new View(this);
        android.graphics.drawable.GradientDrawable scrim = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xF2000000, 0xC8000000, 0x00000000});
        fbScrim.setBackground(scrim);
        FrameLayout.LayoutParams sclp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0);
        sclp.gravity = Gravity.BOTTOM;
        root.addView(fbScrim, sclp);
        root.addView(fbBottom, blpp);

        // 顶栏压一层浅渐变：剧名/客厅/我的在亮画面上也能看清（之前白字压白墙直接糊掉）
        View topScrim = new View(this);
        android.graphics.drawable.GradientDrawable tsg = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB3000000, 0x4D000000, 0x00000000});
        topScrim.setBackground(tsg);
        topScrim.setClickable(false);
        topScrim.setFocusable(false);
        FrameLayout.LayoutParams tscp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, statusBarH() + Ui.dp(this, 92));
        tscp.gravity = Gravity.TOP;
        root.addView(topScrim, tscp);

        // 系列条自己偶尔收不到点击（被同层某个透明 View 挡住），
        // 在 root 最上面盖一个同位置的透明热区，命中一定走它。
        seriesHit = new View(this);
        seriesHit.setBackgroundColor(0x00000000);
        seriesHit.setOnClickListener(v -> openSeriesSheet());
        seriesHit.setVisibility(View.GONE);
        FrameLayout.LayoutParams shlp = new FrameLayout.LayoutParams(0, 0);
        shlp.gravity = Gravity.TOP;
        root.addView(seriesHit, shlp);

        FrameLayout.LayoutParams ftlp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ftlp.gravity = Gravity.BOTTOM;
        ftlp.bottomMargin = Ui.dp(this, feedMode ? 60 : 12);
        root.addView(fbFoot, ftlp);

        refreshFeedMeta();

        // 竖屏全屏时右上角留一个「退出全屏」，不然只能靠返回键
        fbFullExit = pill("✕ 退出全屏", v -> exitFullBare());
        fbFullExit.setVisibility(View.GONE);
        FrameLayout.LayoutParams felp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        felp.gravity = Gravity.TOP | Gravity.END;
        felp.topMargin = statusBarH() + Ui.dp(this, 10);
        felp.rightMargin = Ui.dp(this, 14);
        root.addView(fbFullExit, felp);

        // 动作栏贴着信息块的下沿，等信息块量完再对位（换机型/字号也不会压住文字）
        fbBottom.post(() -> alignRail());
    }

    /** 把信息块摆到画面下沿；画面比例变了（换剧）也要重摆。 */
    private void placeFeedInfo() {
        if (fbBottom == null || fbBottom.getVisibility() != View.VISIBLE) return;
        placeBottomStack();
    }

    /** 竖屏满屏后，底部是「画面上一叠」：信息块贴着入口条往上摆，遮罩跟着一起量。 */
    private void placeBottomStack() {
        if (fbBottom == null || fbBottom.getVisibility() != View.VISIBLE) return;
        ViewGroup.LayoutParams p = fbBottom.getLayoutParams();
        if (p instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) p;
            int navH = bottomNavBox != null && bottomNavBox.getVisibility() == View.VISIBLE
                    ? bottomNavBox.getHeight() : 0;
            int footH = fbFoot == null ? 0 : fbFoot.getHeight();
            int want = navH + footH + Ui.dp(this, feedMode ? 4 : 4);
            if (blp.gravity != Gravity.BOTTOM || blp.bottomMargin != want) {
                blp.gravity = Gravity.BOTTOM;
                blp.topMargin = 0;
                blp.bottomMargin = want;
                fbBottom.setLayoutParams(blp);
            }
            if (fbFoot != null) {
                ViewGroup.LayoutParams fp = fbFoot.getLayoutParams();
                if (fp instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams flp2 = (FrameLayout.LayoutParams) fp;
                    int fwant = navH + Ui.dp(this, feedMode ? 2 : 2);
                    if (flp2.bottomMargin != fwant) {
                        flp2.bottomMargin = fwant;
                        fbFoot.setLayoutParams(flp2);
                    }
                }
            }
        }
        if (fbScrim != null) {
            int[] bl = new int[2];
            fbBottom.getLocationInWindow(bl);
            int top = bl[1] > 0 ? bl[1] - Ui.dp(this, 40) : 0;
            ViewGroup.LayoutParams sp = fbScrim.getLayoutParams();
            if (sp instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams slp = (FrameLayout.LayoutParams) sp;
                int navH2 = bottomNavBox != null && bottomNavBox.getVisibility() == View.VISIBLE
                        ? bottomNavBox.getHeight() : 0;
                int h = Math.max(0, screenPx()[1] - navH2 - top);
                if (slp.height != h || slp.bottomMargin != navH2) {
                    slp.height = h;
                    slp.bottomMargin = navH2;
                    fbScrim.setLayoutParams(slp);
                }
            }
            fbScrim.bringToFront();
            if (fbBottom != null) fbBottom.bringToFront();
            if (fbFoot != null) fbFoot.bringToFront();
            if (fbRail != null) fbRail.bringToFront();
            if (fbTop != null) fbTop.bringToFront();
            if (bottomNavBox != null) bottomNavBox.bringToFront();
            if (fbFullExit != null && fbFullExit.getVisibility() == View.VISIBLE) fbFullExit.bringToFront();
            if (ctl != null) ctl.bringToFront();
            // 倍速玻璃板是点出来的浮层，不能被右侧栏/底部条压住
            if (rateV != null && rateV.getVisibility() == View.VISIBLE) rateV.bringToFront();
        }
        alignRail();
        placeSeriesHit();
    }

    /** 信息块比预期还高（简介长、字号大）时再往上收，保证不压住底部入口。 */
    private void clampInfoAboveFoot() {
        if (fbBottom == null || fbFoot == null) return;
        int[] fl = new int[2];
        fbFoot.getLocationInWindow(fl);
        int ft = fl[1] > 0 ? fl[1] : screenPx()[1];
        int[] bl = new int[2];
        fbBottom.getLocationInWindow(bl);
        int over = bl[1] + fbBottom.getHeight() - (ft - Ui.dp(this, 8));
        if (over <= 0) return;
        ViewGroup.LayoutParams p = fbBottom.getLayoutParams();
        if (!(p instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams blp = (FrameLayout.LayoutParams) p;
        blp.topMargin = Math.max(0, blp.topMargin - over);
        fbBottom.setLayoutParams(blp);
    }

    private void alignRail() {
        if (fbRail == null || fbBottom == null || fbRail.getParent() == null) return;
        if (getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE) return;
        if (fbBottom.getVisibility() != View.VISIBLE) return;
        ViewGroup.LayoutParams p = fbRail.getLayoutParams();
        if (!(p instanceof FrameLayout.LayoutParams)) return;
        FrameLayout.LayoutParams rl = (FrameLayout.LayoutParams) p;
        int[] scr = screenPx();
        int[] bl = new int[2];
        fbBottom.getLocationInWindow(bl);
        int infoTop = bl[1] > 0 ? bl[1] : scr[1] - Ui.dp(this, 200);
        // 竖屏满屏后动作栏直接压在画面上，贴着信息块上沿摆
        int want = Math.max(Ui.dp(this, 80), scr[1] - infoTop + Ui.dp(this, 2));
        if (rl.bottomMargin == want) return;
        rl.bottomMargin = want;
        fbRail.setLayoutParams(rl);
    }

    /** 右侧动作栏的一格：上面大图标，下面小字，跟参考图那种一列一样。 */
    /** 底部评论面板：这一集的评论（就是弹幕那批数据，按时间排），点一条直接跳过去。 */
    private void openComments() {
        if (cmPanel != null) { closeComments(); return; }
        final int n = dmView == null ? 0 : dmView.count();
        int H = getResources().getDisplayMetrics().heightPixels;

        final FrameLayout wrap = new FrameLayout(this);
        wrap.setBackgroundColor(0x8C000000);
        wrap.setOnClickListener(v -> closeComments());

        final LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF151515);
        float r = Ui.dp(this, 20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        sheet.setBackground(bg);
        sheet.setClickable(true);      // 吃掉触摸，别穿透到遮罩

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setPadding(Ui.dp(this, 18), Ui.dp(this, 15), Ui.dp(this, 18), Ui.dp(this, 9));
        TextView tt = new TextView(this);
        tt.setText(n > 0 ? "评论 · 本集 " + n + " 条" : "评论");
        tt.setTextSize(15f);
        tt.setTextColor(0xFFFFFFFF);
        tt.setTypeface(null, android.graphics.Typeface.BOLD);
        head.addView(tt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));

        cmDmBtn = new TextView(this);
        cmDmBtn.setText(dmOn ? "弹幕 开" : "弹幕 关");
        cmDmBtn.setTextSize(11f);
        cmDmBtn.setTextColor(dmOn ? 0xFFFF6A3D : 0x99FFFFFF);
        cmDmBtn.setPadding(Ui.dp(this, 10), Ui.dp(this, 5), Ui.dp(this, 10), Ui.dp(this, 5));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(0x26FFFFFF);
        pill.setCornerRadius(Ui.dp(this, 20));
        cmDmBtn.setBackground(pill);
        cmDmBtn.setOnClickListener(v -> toggleDanmaku());
        head.addView(cmDmBtn);
        sheet.addView(head);

        View line = new View(this);
        line.setBackgroundColor(0x1AFFFFFF);
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 0.6f)));
        llp.leftMargin = Ui.dp(this, 18);
        llp.rightMargin = Ui.dp(this, 18);
        sheet.addView(line, llp);

        android.widget.ScrollView sv = new android.widget.ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 10));

        if (n == 0) {
            TextView empty = new TextView(this);
            empty.setText("这一集还没有评论，等会儿再来看看");
            empty.setTextSize(13f);
            empty.setTextColor(0x80FFFFFF);
            empty.setPadding(Ui.dp(this, 18), Ui.dp(this, 22), Ui.dp(this, 18), Ui.dp(this, 22));
            list.addView(empty);
        }
        java.util.HashSet<String> seenTxt = new java.util.HashSet<>();
        for (int i = 0; i < n; i++) {
            final int at = dmView.timeAt(i);
            String txt = dmView.textAt(i);
            if (txt == null || txt.isEmpty()) continue;
            if (!seenTxt.add(txt)) continue;          // 同一条评论被接口回了两次的，只留一条

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setPadding(Ui.dp(this, 18), Ui.dp(this, 9), Ui.dp(this, 18), Ui.dp(this, 9));
            row.setBackgroundResource(android.R.drawable.list_selector_background);

            TextView tm = new TextView(this);
            tm.setText(at > 1500 ? clock(at) : "—");
            tm.setTextSize(11f);
            tm.setTextColor(0x8CFFFFFF);
            tm.setPadding(0, Ui.dp(this, 2), 0, 0);
            row.addView(tm, new LinearLayout.LayoutParams(Ui.dp(this, 46),
                    ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView tx = new TextView(this);
            tx.setText(txt);
            tx.setTextSize(14f);
            tx.setTextColor(0xEEFFFFFF);
            tx.setLineSpacing(Ui.dp(this, 2), 1.1f);
            row.addView(tx, new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1));

            row.setOnClickListener(v -> {
                try { video.seekTo(at); } catch (Throwable ignored) { }
                closeComments();
                showHint("已跳到 " + clock(at));
                hideHintSoon();
            });
            list.addView(row);
        }
        sv.addView(list);
        sheet.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, (int) (H * 0.56f));
        slp.gravity = Gravity.BOTTOM;
        wrap.addView(sheet, slp);
        rootBox.addView(wrap, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        cmPanel = wrap;
        sheet.setTranslationY(H * 0.56f);
        sheet.animate().translationY(0).setDuration(190).start();
        plog("comments open n=" + n);
    }

    private void closeComments() {
        if (cmPanel == null) return;
        final FrameLayout w = cmPanel;
        cmPanel = null;
        cmDmBtn = null;
        View s = w.getChildAt(0);
        if (s != null) {
            s.animate().translationY(w.getHeight()).setDuration(160)
                    .withEndAction(() -> rootBox.removeView(w)).start();
        } else {
            rootBox.removeView(w);
        }
    }

    /** 弹幕开关：关了就不拉也不画，省流量省电。 */
    private void toggleDanmaku() {
        dmOn = !dmOn;
        if (dmView != null) {
            if (!dmOn) dmView.clearAll();
            else dmView.invalidate();
        }
        syncDmButtons();
        getSharedPreferences("dfz", 0).edit().putBoolean("dmOn", dmOn).apply();
        plog("danmaku switch " + dmOn);
        if (dmOn && (hongguo || feedMode)) {
            dmView.postDelayed(() -> RoomWebActivity.js(
                    "window.__vodDanmakuAt&&window.__vodDanmakuAt(" + index + ")"), 60);
        }
        if (ctl != null) ctl.bump();
        showHint(dmOn ? "弹幕已开" : "弹幕已关");
        hideHintSoon();
    }

    /** 刷剧右栏 / 全屏顶栏 / 评论面板里的弹幕开关，状态一处改、三处一起变。 */
    private void syncDmButtons() {
        boolean on = dmOn;
        if (fbDmIcon != null) fbDmIcon.setTextColor(on ? 0xFFFF6A3D : 0x66FFFFFF);
        if (fbDmLabel != null) {
            fbDmLabel.setText(on ? "弹幕 开" : "弹幕 关");
            fbDmLabel.setTextColor(on ? 0xFFFFD8C7 : 0x66FFFFFF);
        }
        if (dmBarBtn != null) {
            dmBarBtn.setText(on ? "弹幕 开" : "弹幕 关");
            dmBarBtn.setTextColor(on ? 0xFFFFD8C7 : 0x99FFFFFF);
        }
        if (dmCtlBtn != null) {
            dmCtlBtn.setText(on ? "弹幕 开" : "弹幕 关");
            dmCtlBtn.setTextColor(on ? 0xFFFFD8C7 : 0x99FFFFFF);
        }
        if (cmDmBtn != null) {
            cmDmBtn.setText(on ? "弹幕 开" : "弹幕 关");
            cmDmBtn.setTextColor(on ? 0xFFFF6A3D : 0x99FFFFFF);
        }
    }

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
    /** 简介超两行才摆「展开」。量行数得先放开行数限制，量完再收回两行。 */
    private void syncExpand() {
        if (pBlurb == null || fbExpand == null) return;
        if (feedMode) {
            // 刷剧页竖屏画面占得多，简介只留两行，不摆「展开」——
            // 原来放开到 9 行量高度，量完还没收回就被换剧打断，会压到下面的「观看完整短剧」
            // 只留一行：整块信息再往下挪一行的高度，给烧录字幕让位
            pBlurb.setMaxLines(1);
            pBlurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
            fbExpand.setVisibility(View.GONE);
            return;
        }
        String t = pBlurb.getText() == null ? "" : pBlurb.getText().toString();
        if (t.equals(expandFor)) return;
        expandFor = t;
        fbExpand.setText("展开");
        pBlurb.setMaxLines(9);
        pBlurb.setEllipsize(null);
        pBlurb.postDelayed(new Runnable() {
            public void run() {
                if (pBlurb == null || fbExpand == null) return;
                int n = pBlurb.getLayout() == null ? 0 : pBlurb.getLayout().getLineCount();
                boolean over = n > 2;
                pBlurb.setMaxLines(2);
                pBlurb.setEllipsize(android.text.TextUtils.TruncateAt.END);
                fbExpand.setVisibility(over ? View.VISIBLE : View.GONE);
            }
        }, 60);
    }

    /** 「全屏观看」只对横屏片有意义：竖屏片本来就满屏，不再摆这个按钮。 */
    private void syncFullBtn() {
        if (fbFull == null) return;
        int w = vw > 0 ? vw : fitW, h = vh > 0 ? vh : fitH;
        boolean land = w > 0 && h > 0 && w > h;
        fbFull.setVisibility(land && portrait ? View.VISIBLE : View.GONE);
    }

    private void refreshFeedMeta() {
        if (fbBottom == null) return;
        syncFullBtn();
        if (fbEpChip != null) fbEpChip.setText("第 " + (index + 1) + " 集");
        if (fbSumChip != null) fbSumChip.setText(total > 0 ? "全 " + total + " 集" : "短剧");
        if (pBlurb != null) {
            boolean has = pBlurb.getText() != null && pBlurb.getText().toString().trim().length() > 0;
            pBlurb.setVisibility(has ? View.VISIBLE : View.GONE);
            syncExpand();
        }
        if (fbEntryText != null) {
            if (feedMode) {
                fbEntryText.setText(total > 0 ? ("观看完整短剧 · 全" + total + "集") : "观看完整短剧");
            } else if (total > 0 && index + 1 >= total) {
                fbEntryText.setText("本剧已播完 · 去选集");
            } else if (total > 0) {
                fbEntryText.setText("下一集 · 第 " + (index + 2) + " 集 / 全 " + total + " 集");
            } else {
                fbEntryText.setText("下一集");
            }
        }
    }


    /* ───────── 系列剧：小条 + 底部面板 ───────── */

    private TextView seriesText(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s == null ? "" : s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        return t;
    }

    private String seriesWan(long n) {
        if (n >= 100000000L) return trim1(n / 100000000d) + "亿";
        if (n >= 10000L) return trim1(n / 10000d) + "万";
        return String.valueOf(Math.max(0, n));
    }

    private String trim1(double v) {
        String s = String.format(Locale.US, "%.1f", v);
        if (s.endsWith(".0")) s = s.substring(0, s.length() - 2);
        return s;
    }

    private String jsq(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'");
    }

    /** 数据到了：刷新小条；面板开着就原地重画。 */
    void onSeriesJson(String fid, String json) {
        if (!feedMode) return;
        if (feedId != null && !feedId.isEmpty() && fid != null && !fid.isEmpty()
                && !feedId.equals(fid)) return;
        if (json == null || json.isEmpty()) return;
        try {
            seriesData = new JSONObject(json);
            plog("series json fid=" + fid + " multi=" + seriesData.optBoolean("multi")
                    + " n=" + seriesData.optInt("seasonCount"));
            seriesFid = fid == null ? "" : fid;
            seriesLoading = false;
            refreshSeriesBar();
            if (seriesSheet != null) renderSeriesSheet();
        } catch (Throwable e) {
            plog("series json bad " + e.getMessage());
        }
    }

    /** 剧名上方的小条：只有多季剧才显示。 */
    private void refreshSeriesBar() {
        if (fbSeriesBar == null || fbSeriesText == null) return;
        if (!feedMode || seriesData == null) {
            fbSeriesBar.setVisibility(View.GONE);
            if (seriesHit != null) seriesHit.setVisibility(View.GONE);
            return;
        }
        boolean multi = seriesData.optBoolean("multi", false);
        int n = seriesData.optInt("seasonCount", 0);
        if (!multi || n <= 0) {
            fbSeriesBar.setVisibility(View.GONE);
            if (seriesHit != null) seriesHit.setVisibility(View.GONE);
            return;
        }
        int cur = seriesData.optInt("seasonIndex", 0);
        StringBuilder sb = new StringBuilder("系列剧");
        if (n > 1) sb.append(" · 已上线").append(n).append("季");
        else if (cur > 0) sb.append(" · 第").append(cur).append("季");
        long fc = seriesData.optLong("followedCnt", 0);
        if (fc > 0) sb.append("｜共").append(seriesWan(fc)).append("人在追");
        fbSeriesText.setText(sb.toString());
        fbSeriesBar.setVisibility(View.VISIBLE);
        fbSeriesBar.post(this::placeSeriesHit);
    }

    /** 把透明热区贴到系列条上；信息块换位置时也要跟着挪。 */
    private void placeSeriesHit() {
        if (seriesHit == null || fbSeriesBar == null || rootBox == null) return;
        if (seriesSheet != null) { seriesHit.setVisibility(View.GONE); return; }
        if (fbSeriesBar.getVisibility() != View.VISIBLE || fbSeriesBar.getWidth() <= 0
                || fbSeriesBar.getHeight() <= 0) {
            seriesHit.setVisibility(View.GONE);
            return;
        }
        int[] b = new int[2], r = new int[2];
        fbSeriesBar.getLocationInWindow(b);
        rootBox.getLocationInWindow(r);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) seriesHit.getLayoutParams();
        lp.width = fbSeriesBar.getWidth();
        lp.height = fbSeriesBar.getHeight();
        lp.leftMargin = b[0] - r[0];
        lp.topMargin = b[1] - r[1];
        seriesHit.setLayoutParams(lp);
        seriesHit.setVisibility(View.VISIBLE);
        seriesHit.bringToFront();
    }

    /** 换剧时先把上一部的小条和面板收掉，别让旧数据闪一下。 */
    private void clearSeries() {
        seriesData = null;
        seriesFid = "";
        seriesLoading = false;
        closeSeriesSheet();
        if (fbSeriesBar != null) fbSeriesBar.setVisibility(View.GONE);
        if (seriesHit != null) seriesHit.setVisibility(View.GONE);
    }

    private void openSeriesSheet() {
        plog("series click feed=" + feedMode + " data=" + (seriesData != null));
        if (!feedMode || rootBox == null) return;
        if (seriesSheet != null) return;
        int[] scr = screenPx();
        int sheetH = Math.max(Ui.dp(this, 420), (int) (scr[1] * 0.66f));

        // 不用 Dialog：MIUI 深色模式会把独立窗口里的深色字强行提亮。
        // 直接在播放器根布局里盖一层浮层，颜色跟播放器同一套渲染。
        final FrameLayout overlay = new FrameLayout(this);
        overlay.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        overlay.setClickable(true);
        overlay.setOnClickListener(v -> closeSeriesSheet());

        View scrim = new View(this);
        scrim.setBackgroundColor(0x99000000);
        overlay.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF2A2620);
        float r = Ui.dp(this, 20);
        bg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        root.setBackground(bg);
        root.setPadding(0, Ui.dp(this, 6), 0, 0);
        root.setClickable(true);
        root.setOnClickListener(v -> { });
        FrameLayout.LayoutParams slp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, sheetH);
        slp.gravity = Gravity.BOTTOM;
        overlay.addView(root, slp);

        View handle = new View(this);
        GradientDrawable hg = new GradientDrawable();
        hg.setColor(0xFF6B5F4E);
        hg.setCornerRadius(Ui.dp(this, 2));
        handle.setBackground(hg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                Ui.dp(this, 36), Ui.dp(this, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.topMargin = Ui.dp(this, 2);
        root.addView(handle, hlp);

        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        sv.setClipToPadding(false);
        seriesSheetBody = new LinearLayout(this);
        seriesSheetBody.setOrientation(LinearLayout.VERTICAL);
        seriesSheetBody.setPadding(Ui.dp(this, 16), Ui.dp(this, 4),
                Ui.dp(this, 16), Ui.dp(this, 24));
        sv.addView(seriesSheetBody, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay.setAlpha(0f);
        rootBox.addView(overlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        seriesSheet = overlay;
        seriesSheetPanel = root;
        seriesWasPlaying = video != null && video.isPlaying();
        if (seriesWasPlaying) { try { video.pause(); } catch (Throwable ignored) { } }
        if (seriesHit != null) seriesHit.setVisibility(View.GONE);

        if (seriesData == null) {
            seriesLoading = true;
            RoomWebActivity.js("window.__vodFeedSeries&&window.__vodFeedSeries('" + jsq(feedId) + "')");
            ui.postDelayed(new Runnable() {
                public void run() {
                    if (seriesSheet != null && seriesData == null && seriesLoading) {
                        seriesLoading = false;
                        renderSeriesSheet();
                    }
                }
            }, 9000);
        }
        renderSeriesSheet();

        overlay.animate().alpha(1f).setDuration(160).start();
        root.setTranslationY(sheetH);
        root.animate().translationY(0).setDuration(220).start();
    }

    private void closeSeriesSheet() {
        if (seriesSheet == null) return;
        final FrameLayout overlay = seriesSheet;
        final LinearLayout panel = seriesSheetPanel;
        final boolean resume = seriesWasPlaying;
        seriesWasPlaying = false;
        seriesSheet = null;
        seriesSheetPanel = null;
        seriesSheetBody = null;
        if (panel != null) {
            panel.animate().translationY(panel.getHeight()).setDuration(160)
                    .withEndAction(() -> {
                        if (overlay.getParent() instanceof ViewGroup)
                            ((ViewGroup) overlay.getParent()).removeView(overlay);
                        if (rootBox != null) rootBox.post(this::placeSeriesHit);
                    }).start();
            overlay.animate().alpha(0f).setDuration(190).start();
        } else if (overlay.getParent() instanceof ViewGroup) {
            ((ViewGroup) overlay.getParent()).removeView(overlay);
        }
        if (resume && video != null && !isFinishing()) {
            try { video.start(); } catch (Throwable ignored) { }
        }
    }

    private void renderSeriesSheet() {
        if (seriesSheetBody == null) return;
        seriesSheetBody.removeAllViews();
        if (seriesData == null) {
            if (seriesLoading) addSeriesLoading();
            else addSeriesRetry();
            return;
        }
        String book = seriesData.optString("originalBook", "");
        if (book != null && !book.isEmpty()) addBookRow(book);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams trp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trp.topMargin = Ui.dp(this, 14);
        titleRow.setPadding(0, 0, 0, Ui.dp(this, 2));
        TextView title = seriesText("系列剧", 21f, 0xFFF5F1E8, true);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        seriesSheetBody.addView(titleRow, trp);

        JSONArray arr = seriesData.optJSONArray("seasons");
        if (arr == null || arr.length() == 0) {
            TextView empty = seriesText("没找到同系列的其他季", 13f, 0xFFB5AC9C, false);
            empty.setPadding(0, Ui.dp(this, 30), 0, Ui.dp(this, 30));
            seriesSheetBody.addView(empty);
            return;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject s = arr.optJSONObject(i);
            if (s == null) continue;
            addSeasonRow(s, i == arr.length() - 1);
        }
    }

    private void addSeriesLoading() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, Ui.dp(this, 70), 0, Ui.dp(this, 40));
        ProgressBar pb = new ProgressBar(this);
        box.addView(pb, new LinearLayout.LayoutParams(Ui.dp(this, 34), Ui.dp(this, 34)));
        TextView t = seriesText("正在找同系列…", 13f, 0xFFB5AC9C, false);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = Ui.dp(this, 12);
        box.addView(t, tlp);
        seriesSheetBody.addView(box);
    }

    private void addSeriesRetry() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER_HORIZONTAL);
        box.setPadding(0, Ui.dp(this, 60), 0, Ui.dp(this, 40));
        TextView t = seriesText("同系列没取到，可能是红果接口慢了", 13f, 0xFFB5AC9C, false);
        box.addView(t);
        TextView btn = seriesText("重试", 13f, 0xFFFF9A5A, true);
        btn.setGravity(Gravity.CENTER);
        btn.setPadding(Ui.dp(this, 20), Ui.dp(this, 8), Ui.dp(this, 20), Ui.dp(this, 8));
        btn.setBackground(Ui.round(this, 0xFF3A2A1C, 0, 16));
        btn.setOnClickListener(v -> {
            seriesLoading = true;
            renderSeriesSheet();
            RoomWebActivity.js("window.__vodFeedSeries&&window.__vodFeedSeries('" + jsq(feedId) + "')");
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = Ui.dp(this, 16);
        box.addView(btn, blp);
        seriesSheetBody.addView(box);
    }

    private void addBookRow(String book) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10));
        row.setBackground(Ui.round(this, 0xFF35302A, 0, 12));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.topMargin = Ui.dp(this, 12);
        row.setLayoutParams(rlp);

        TextView ic = seriesText("书", 9.5f, 0xFFFFFFFF, true);
        ic.setGravity(Gravity.CENTER);
        ic.setBackground(Ui.round(this, 0xFF4A4033, 0, 5));
        row.addView(ic, new LinearLayout.LayoutParams(Ui.dp(this, 22), Ui.dp(this, 22)));

        TextView t = seriesText("原著小说《" + book + "》", 13f, 0xFFF5F1E8, false);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tlp.leftMargin = Ui.dp(this, 8);
        row.addView(t, tlp);

        TextView ar = seriesText("›", 16f, 0xFFB5AC9C, false);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = Ui.dp(this, 6);
        row.addView(ar, alp);
        row.setOnClickListener(v -> Toast.makeText(this,
                "原著小说：《" + book + "》", Toast.LENGTH_SHORT).show());
        seriesSheetBody.addView(row);
    }

    private void addSeasonRow(JSONObject s, boolean last) {
        final String id = s.optString("id", "");
        final int season = s.optInt("season", 1);
        final boolean upcoming = s.optBoolean("upcoming", false);
        final boolean current = id.equals(feedId);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.TOP);
        row.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 14));
        row.setOnClickListener(v -> {
            if (upcoming) {
                Toast.makeText(this, "第" + season + "季还没上线，先点预约", Toast.LENGTH_SHORT).show();
            } else {
                playSeason(id);
            }
        });

        ImageView cover = new ImageView(this);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setBackground(Ui.round(this, 0xFFE6DFD2, 0, 8));
        cover.setClipToOutline(true);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                Ui.dp(this, 74), Ui.dp(this, 98));
        row.addView(cover, clp);
        loadCover(cover, s.optString("cover", ""));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams colp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        colp.leftMargin = Ui.dp(this, 12);
        colp.rightMargin = Ui.dp(this, 8);
        row.addView(col, colp);

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        String rowTitle = seriesData.optString("seriesTitle", "");
        if (rowTitle.isEmpty()) rowTitle = s.optString("name", "");
        TextView title = seriesText(rowTitle, 15.5f, 0xFFF5F1E8, true);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        titleRow.addView(title, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(titleRow);

        StringBuilder meta = new StringBuilder();
        if (upcoming) meta.append("预告 · ");
        meta.append("第").append(season).append("季");
        String genre = s.optString("genre", "");
        String actors = s.optString("actors", "");
        String score = s.optString("score", "");
        if (!genre.isEmpty()) meta.append(" · ").append(genre);
        if (!score.isEmpty()) meta.append(" · ").append(score);
        if (!actors.isEmpty()) meta.append(" · ").append(actors);
        TextView metaV = seriesText(meta.toString(), 11.5f, 0xFFB5AC9C, false);
        metaV.setSingleLine(true);
        metaV.setEllipsize(android.text.TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mlp.topMargin = Ui.dp(this, 3);
        col.addView(metaV, mlp);

        String blurb = s.optString("blurb", "");
        if (!blurb.isEmpty()) {
            TextView bv = seriesText(blurb, 12f, 0xFFC9C0B0, false);
            bv.setMaxLines(2);
            bv.setEllipsize(android.text.TextUtils.TruncateAt.END);
            bv.setLineSpacing(Ui.dp(this, 1), 1f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            blp.topMargin = Ui.dp(this, 5);
            col.addView(bv, blp);
        }

        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        stats.setGravity(Gravity.CENTER_VERTICAL);
        String heat = s.optString("heatText", "");
        if (!heat.isEmpty()) stats.addView(seasonChip(heat));
        String likes = s.optString("likesText", "");
        long likeN = s.optLong("likes", 0);
        if (likeN > 0 && !likes.isEmpty()) stats.addView(seasonChip(likes));
        else {
            long fc = s.optLong("followedCnt", 0);
            if (fc > 0) stats.addView(seasonChip(upcoming ? seriesWan(fc) + "人预约" : seriesWan(fc) + "人在追"));
        }
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = Ui.dp(this, 6);
        col.addView(stats, slp);

        final boolean on = s.optBoolean(upcoming ? "res" : "fav", false);
        TextView btn = seriesText(upcoming ? (on ? "已预约" : "预约") : (on ? "已收藏" : "收藏"),
                12f, 0xFFF5F1E8, false);
        btn.setGravity(Gravity.CENTER);
        styleSeasonBtn(btn, on, upcoming);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                Ui.dp(this, 70), Ui.dp(this, 32));
        blp2.topMargin = Ui.dp(this, 22);
        row.addView(btn, blp2);
        btn.setOnClickListener(v -> {
            boolean now = !s.optBoolean(upcoming ? "res" : "fav", false);
            try { s.put(upcoming ? "res" : "fav", now); } catch (Throwable ignored) { }
            btn.setText(upcoming ? (now ? "已预约" : "预约") : (now ? "已收藏" : "收藏"));
            styleSeasonBtn(btn, now, upcoming);
            String fn = upcoming ? "__vodSeriesRes" : "__vodSeriesFav";
            RoomWebActivity.js("window." + fn + "&&window." + fn + "('" + jsq(id) + "')");
        });

        seriesSheetBody.addView(row);
        if (!last) {
            View line = new View(this);
            line.setBackgroundColor(0xFF3D362D);
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 1);
            llp.leftMargin = Ui.dp(this, 86);
            seriesSheetBody.addView(line, llp);
        }
    }

    private TextView seasonChip(String s) {
        TextView t = seriesText(s, 11f, 0xFFFF9A5A, false);
        t.setPadding(Ui.dp(this, 7), Ui.dp(this, 3), Ui.dp(this, 7), Ui.dp(this, 3));
        t.setBackground(Ui.round(this, 0xFF3A2A1C, 0, 4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, 6);
        t.setLayoutParams(lp);
        return t;
    }

    private void styleSeasonBtn(TextView b, boolean on, boolean upcoming) {
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this, 15));
        if (on) {
            bg.setColor(0xFF4A4033);
            b.setTextColor(0xFFB5AC9C);
        } else if (upcoming) {
            bg.setColor(0xFF3A2A1C);
            b.setTextColor(0xFFFF9A5A);
        } else {
            bg.setColor(0xFF3A342C);
            b.setTextColor(0xFFF5F1E8);
        }
        b.setBackground(bg);
    }

    private void playSeason(String id) {
        if (id == null || id.isEmpty()) return;
        seriesWasPlaying = false;
        closeSeriesSheet();
        RoomWebActivity.js("window.__vodSeriesPlay&&window.__vodSeriesPlay('" + jsq(id) + "')");
        ui.postDelayed(new Runnable() {
            public void run() { if (!isFinishing()) finish(); }
        }, 120);
    }

    private void loadCover(final ImageView iv, final String url) {
        if (url == null || url.isEmpty()) return;
        Bitmap old = coverCache.get(url);
        if (old != null) {
            iv.setImageBitmap(old);
            return;
        }
        iv.setTag(url);
        new Thread(new Runnable() {
            public void run() {
                final Bitmap b = fetchCover(url);
                if (b == null) return;
                coverCache.put(url, b);
                ui.post(new Runnable() {
                    public void run() {
                        if (url.equals(iv.getTag())) iv.setImageBitmap(b);
                    }
                });
            }
        }, "dfz-cover").start();
    }

    private Bitmap fetchCover(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 10; MIX 2S) "
                    + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/83.0.4103.101 Mobile Safari/537.36");
            c.setRequestProperty("Accept", "image/*");
            int code = c.getResponseCode();
            if (code >= 400) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            byte[] raw = bo.toByteArray();
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
            int max = Math.max(o.outWidth, o.outHeight);
            int sample = 1;
            while (max / sample > 360) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            return BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
        } catch (Throwable e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /* ───────── 刷剧占位层 ───────── */

    /** 换剧占位：整块黑板 + 淡封面 + 剧名 + 「正在接入」。视频准备好了就淡出。 */
    private void buildFeedPlaceholder(FrameLayout root) {
        phBox = new FrameLayout(this);
        phBox.setBackgroundColor(0xFF0A0A0A);
        phBox.setVisibility(View.GONE);

        phCover = new ImageView(this);
        phCover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        phCover.setAlpha(0.45f);
        phBox.addView(phCover, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        View veil = new View(this);
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xD9000000, 0x66000000, 0x33000000});
        veil.setBackground(g);
        phBox.addView(veil, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        phTitle = new TextView(this);
        phTitle.setTextColor(0xFFF7F2E8);
        phTitle.setTextSize(17f);
        phTitle.setGravity(Gravity.CENTER);
        phTitle.setMaxLines(2);
        phTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);
        phTitle.setPadding(Ui.dp(this, 30), 0, Ui.dp(this, 30), 0);
        phTitle.setShadowLayer(10, 0, 2, 0xCC000000);
        col.addView(phTitle);

        phTip = new TextView(this);
        phTip.setText("正在接入…");
        phTip.setTextColor(0xCCEFE9DF);
        phTip.setTextSize(12f);
        phTip.setGravity(Gravity.CENTER);
        phTip.setPadding(0, Ui.dp(this, 10), 0, 0);
        col.addView(phTip);

        LinearLayout acts = new LinearLayout(this);
        acts.setOrientation(LinearLayout.HORIZONTAL);
        acts.setGravity(Gravity.CENTER);
        acts.setPadding(0, Ui.dp(this, 18), 0, 0);
        acts.setVisibility(View.GONE);

        phRetry = phButton("重试本集", 0xFFEE6C2F);
        phRetry.setOnClickListener(v -> {
            if (epWait >= 0) {
                epWaitTries = 0;
                setPhActions(false, false);
                if (phTip != null) phTip.setText("正在重试本集…");
                ui.removeCallbacks(epWaitTimeout);
                epWaitTimeout.run();
            } else if (awaitingFeed >= 0) {
                feedWaitTries = 0;
                setPhActions(false, false);
                if (phTip != null) phTip.setText("正在重试这一部…");
                RoomWebActivity.js("window.__vodFeedRetry&&window.__vodFeedRetry(" + awaitingFeed + ")");
                ui.removeCallbacks(feedWaitTimeout);
                ui.postDelayed(feedWaitTimeout, 2500);
            }
        });
        phNext = phButton("下一集", 0x33FFFFFF);
        phNext.setOnClickListener(v -> {
            setPhActions(false, false);
            if (epWait >= 0) {
                int ep = epWait;
                epWait = -1;
                ui.removeCallbacks(epWaitTimeout);
                hideFeedPlaceholder();
                if (ep + 1 < total) epSkipTo(ep + 1);
                else { showHint("已经是最后一集了"); hideHintSoon(); }
            } else if (awaitingFeed >= 0) {
                awaitingFeed = -1;
                ui.removeCallbacks(feedWaitTimeout);
                hideFeedPlaceholder();
                goNextFeed();
            }
        });
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        blp.rightMargin = Ui.dp(this, 10);
        acts.addView(phRetry, blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 38));
        acts.addView(phNext, blp2);
        col.addView(acts);
        phActions = acts;

        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER;
        phBox.addView(col, clp);

        root.addView(phBox, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private int feedWaitTries = 0;
    /** 刷剧也一样：这一部接不上就换线路重试，不自动滑走；最后给用户「重试 / 下一部」。 */
    private final Runnable feedWaitTimeout = new Runnable() {
        public void run() {
            if (phBox == null || phBox.getVisibility() != View.VISIBLE) return;
            final int idx = awaitingFeed;
            if (idx < 0 || idx != feedIndex) return;
            if (feedWaitTries >= EP_TRIES_MAX) {
                ui.removeCallbacks(this);
                if (phTip != null) phTip.setText("这一部暂时接不上\n换了 " + EP_TRIES_MAX
                        + " 次线路还没通，可以点「重试本集」或手动滑到下一部");
                setPhActions(true, true);
                plog("feed error panel idx=" + idx);
                return;
            }
            feedWaitTries++;
            plog("feed retry " + feedWaitTries + "/" + EP_TRIES_MAX + " idx=" + idx);
            if (phTip != null) phTip.setText("正在换线路重试 "
                    + feedWaitTries + "/" + EP_TRIES_MAX + "…");
            setPhActions(false, false);
            RoomWebActivity.js("window.__vodFeedRetry&&window.__vodFeedRetry(" + idx + ")");
            ui.postDelayed(this, feedWaitTries <= 2 ? 4500 : 6000);
        }
    };

    /** 立刻铺一张占位页：封面先给，地址到了再换成真画面。 */
    private void showFeedPlaceholder(FeedCard c) {
        if (phBox == null) return;
        phTitle.setText(c == null || c.title == null || c.title.isEmpty() ? "下一部" : c.title);
        phTip.setText("正在接入…");
        setPhActions(false, false);
        if (phCover != null) {
            phCover.setImageDrawable(null);
            phCover.setAlpha(0.45f);
            if (c != null && c.cover != null && !c.cover.isEmpty()) loadCover(phCover, c.cover);
        }
        // ★ 只把占位层放回「视频上面、所有 UI 下面」的第 1 层。
        //   千万不能对 fbMenu/fbClose 这些子 View 调 bringToFront：LinearLayout 里
        //   bringToFront 会改变子 View 顺序，顶栏会变成「推荐 | 客厅 ✕」。
        if (rootBox != null && phBox.getParent() == rootBox) {
            rootBox.removeView(phBox);
            rootBox.addView(phBox, rootBox.getChildCount(), new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        phBox.setAlpha(0f);
        phBox.setVisibility(View.VISIBLE);
        phBox.animate().alpha(1f).setDuration(110).start();
        feedWaitTries = 0;
        ui.removeCallbacks(feedWaitTimeout);
        ui.postDelayed(feedWaitTimeout, 4200);
    }

    private void hideFeedPlaceholder() {
        ui.removeCallbacks(feedWaitTimeout);
        feedWaitTries = 0;
        setPhActions(false, false);
        if (phBox == null || phBox.getVisibility() != View.VISIBLE) return;
        awaitingFeed = -1;
        phBox.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
            public void run() {
                if (phBox != null) phBox.setVisibility(View.GONE);
            }
        }).start();
    }

    /* ───────── 刷剧 ───────── */

    /** 告诉网页：原生现在停在第几格。网页据此备后面 4 部、列表不够就扩池。 */
    private void notifyFeedShown() {
        if (feedId == null || feedId.isEmpty()) return;
        RoomWebActivity.js("window.__vodFeedShown&&window.__vodFeedShown('" + feedId + "'," + feedIndex + ")");
        RoomWebActivity.js("window.__vodFeedFill&&window.__vodFeedFill()");
    }

    /** 切到「下一部剧」：有地址就直接换源，没地址就先铺封面占位——
     *  手感和抖音一样，滑一下就翻页，绝不再弹回原位等「下一部马上来」。 */
    private void goNextFeed() {
        final int target = feedIndex + 1;
        FeedCard c = feedCards.get(target);
        if (c == null) { c = new FeedCard(); feedCards.put(target, c); }

        // 记下这一页，下滑/返回时能原样回来（带列表下标）
        feedHist.add(new String[]{feedUrl == null ? "" : feedUrl,
                pTitle == null ? "" : pTitle.getText().toString(),
                pBlurb == null ? "" : pBlurb.getText().toString(),
                String.valueOf(total), feedId == null ? "" : feedId,
                String.valueOf(feedIndex)});
        if (feedHist.size() > 40) feedHist.remove(0);

        feedIndex = target;
        feedUrl = c.url == null ? "" : c.url;
        feedId = c.id == null ? "" : c.id;
        playFid = feedId;
        clearSeries();
        clearEpCache();
        if (dmView != null) dmView.clearAll();
        pTitle.setText(c.title == null ? "" : c.title);
        if (pBlurb != null) pBlurb.setText(c.blurb == null ? "" : c.blurb);
        total = c.total; index = 0;
        refreshBar(); updateEpLabel(); refreshFeedMeta();
        setFeedFav(false);
        syncTitles();

        if (feedUrl.isEmpty()) {
            // 地址还没解好：立刻翻页 + 铺封面，等 hgFeedCard 把地址送到
            awaitingFeed = target;
            showFeedPlaceholder(c);
        } else {
            awaitingFeed = -1;
            hideFeedPlaceholder();
            try {
                curUri = Uri.parse(feedUrl);
                errCount = 0;
                vw = 0; vh = 0;
                video.setTranslationY(0);
                lastSetUriAt = System.currentTimeMillis();
                playSrc(curUri);
                video.start();
                fit();
                watchAspect();
                watchPrepare();
            } catch (Throwable e) {
                awaitingFeed = target;
                showFeedPlaceholder(c);
            }
        }
        // 告诉网页「现在停在第几部」，让它把后面几部一起备起来 & 列表不够时扩池
        notifyFeedShown();
        RoomWebActivity.js("window.__vodFeedFill&&window.__vodFeedFill()");
        quietController(false);
        hideHintSoon();
    }

    /** 下滑回上一部（原生自己记着走过的路，不用问网页） */
    private void goPrevFeed() {
        if (feedHist.isEmpty()) { bounceBack(); return; }
        String[] h = feedHist.remove(feedHist.size() - 1);
        feedUrl = h[0] == null ? "" : h[0];
        feedId = h[4] == null ? "" : h[4];
        playFid = feedId;
        int idx = -1;
        try { idx = Integer.parseInt(h.length > 5 ? h[5] : "-1"); } catch (Throwable ignored) { }
        if (idx >= 0) feedIndex = idx;
        clearSeries();
        clearEpCache();
        if (dmView != null) dmView.clearAll();
        pTitle.setText(h[1] == null ? "" : h[1]);
        if (pBlurb != null) pBlurb.setText(h[2] == null ? "" : h[2]);
        try { total = Integer.parseInt(h[3]); } catch (Throwable ignored) { total = 0; }
        index = 0;
        refreshBar(); updateEpLabel(); refreshFeedMeta();
        setFeedFav(false);
        syncTitles();
        if (feedUrl.isEmpty()) {
            FeedCard c = feedCards.get(feedIndex);
            awaitingFeed = feedIndex;
            showFeedPlaceholder(c);
        } else {
            awaitingFeed = -1;
            hideFeedPlaceholder();
            try {
                curUri = Uri.parse(feedUrl);
                errCount = 0;
                video.setTranslationY(0);
                video.setAlpha(0f);
                fadeInPending = true;
                playSrc(curUri);
                video.start();
                fit();
                watchAspect();
                watchPrepare();
            } catch (Throwable e) { return; }
        }
        notifyFeedShown();
        RoomWebActivity.js("window.__vodFeedFill&&window.__vodFeedFill()");
        quietController(false);
        hideHintSoon();
    }

    /** 网页推进来的一格：先元数据后地址，随时可以覆盖更新。 */
    void onFeedCard(int idx, String json) {
        if (idx < 0) return;
        FeedCard c = feedCards.get(idx);
        if (c == null) { c = new FeedCard(); feedCards.put(idx, c); }
        boolean gotUrl = false;
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            String id = o.optString("id", "");
            if (!id.isEmpty()) c.id = id;
            String t = o.optString("title", "");
            if (!t.isEmpty()) c.title = t;
            if (o.has("blurb")) c.blurb = o.optString("blurb", "");
            String cv = o.optString("cover", "");
            if (!cv.isEmpty()) c.cover = cv;
            int n = o.optInt("total", 0);
            if (n > 0) c.total = n;
            String u = o.optString("url", "");
            if (!u.isEmpty()) { c.url = u; gotUrl = true; }
        } catch (Exception ignored) { }
        plog("card idx=" + idx + " feedIndex=" + feedIndex + " await=" + awaitingFeed
                + " id=" + (gotUrl ? "url" : "meta") + " " + (c.id == null ? "" : c.id));
        // 已经翻过去的格子不能反过来改当前页
        if (idx < feedIndex) return;
        if (idx == feedIndex && !gotUrl) {
            // 当前正停在这一格（占位中/或已在播）：只更新文案，不动播放
            if (!c.title.isEmpty()) pTitle.setText(c.title);
            if (pBlurb != null && !c.blurb.isEmpty()) pBlurb.setText(c.blurb);
            if (c.total > 0) { total = c.total; refreshBar(); updateEpLabel(); refreshFeedMeta(); }
        }
        // ★ 原来只看下标：网页的下标和原生这边一旦错开一位（快照片单恢复、
        //   扩池插队都会错开），带地址的卡片就永远落不到正在等的那一格上 ——
        //   表现是占位页一直白着、永远不出画面。所以再加一条按剧 id 认人。
        boolean same = idx == awaitingFeed
                || (awaitingFeed >= 0 && c.id != null && !c.id.isEmpty()
                    && feedId != null && c.id.equals(feedId));
        if (awaitingFeed >= 0 && same && !c.url.isEmpty()) {
            awaitingFeed = -1;
            feedUrl = c.url;
            feedId = c.id;
            playFid = feedId;
            total = c.total;
            index = 0;
            if (!c.title.isEmpty()) pTitle.setText(c.title);
            if (pBlurb != null && !c.blurb.isEmpty()) pBlurb.setText(c.blurb);
            refreshBar(); updateEpLabel(); refreshFeedMeta(); syncTitles();
            try {
                curUri = Uri.parse(c.url);
                errCount = 0;
                vw = 0; vh = 0;
                lastSetUriAt = System.currentTimeMillis();
                video.setTranslationY(0);
                playSrc(curUri);
                video.start();
                fit();
                watchAspect();
                watchPrepare();
            } catch (Throwable ignored) { }
            notifyFeedShown();
            quietController(false);
        }
        // 队列不用留太长：已经过去两格以上的清掉，省内存
        java.util.Iterator<Integer> it = feedCards.keySet().iterator();
        while (it.hasNext()) {
            if (it.next() < feedIndex - 2) it.remove();
        }
    }

    // ==================== 播放器里的「搜红果」 ====================
    // 只搜红果自有源：网页 /api/search 出来的是采集站 m3u8，原生 MediaPlayer 播不了。
    // 搜索框是原生浮层，不跳走；选中一部直接开新播放器接着播。
    private View qsMask = null;
    private EditText qsInput = null;
    private LinearLayout qsList = null;
    private TextView qsTip = null;
    private boolean qsBusy = false;
    private boolean qsPickPending = false;

    static void pushSearchDone(final String json) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.onSearchDone(json); }
        });
    }

    static void pushSearchPick(final String json) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.onSearchPick(json); }
        });
    }

    private void buildQuickSearch(FrameLayout root) {
        FrameLayout mask = new FrameLayout(this);
        mask.setBackgroundColor(0xF20A0908);
        mask.setVisibility(View.GONE);
        mask.setClickable(true);
        mask.setOnClickListener(v -> closeQuickSearch());
        // 播放器里还有一层全屏手势/控制层，是 setContentView 之后才加的；
        // 不抬高 z 的话浮层虽然画在上面，触摸却全被那层吃掉（按钮点不动）。
        mask.setElevation(Ui.dp(this, 40));
        qsMask = mask;

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setClickable(true);
        GradientDrawable pg = new GradientDrawable();
        pg.setColor(0xFF14120F);
        pg.setCornerRadius(Ui.dp(this, 20));
        pg.setStroke(Ui.dp(this, 1), 0x26FFFFFF);
        panel.setBackground(pg);
        panel.setPadding(Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 14), Ui.dp(this, 10));

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView ttl = new TextView(this);
        ttl.setText("搜红果");
        ttl.setTextSize(15f);
        ttl.setTextColor(0xFFF4EEE2);
        ttl.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        head.addView(ttl, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView cancel = new TextView(this);
        cancel.setText("关闭");
        cancel.setTextSize(13f);
        cancel.setTextColor(0xFFB9AE9C);
        // 文字太小时手指很难点中，撑到 44dp 高、够宽的一块再挂点击
        cancel.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 6), Ui.dp(this, 10));
        cancel.setMinHeight(Ui.dp(this, 44));
        cancel.setMinWidth(Ui.dp(this, 48));
        cancel.setGravity(Gravity.CENTER_VERTICAL);
        cancel.setOnClickListener(v -> closeQuickSearch());
        head.addView(cancel);
        panel.addView(head);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 44));
        rlp.topMargin = Ui.dp(this, 10);

        EditText in = new EditText(this);
        in.setSingleLine(true);
        in.setTextSize(14f);
        in.setTextColor(0xFFF4EEE2);
        in.setHintTextColor(0xFF7C746A);
        in.setHint("剧名，比如「赘婿」「鬼吹灯」");
        in.setBackgroundColor(0x00000000);
        in.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 8), 0);
        in.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        in.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        in.setOnEditorActionListener((v, actionId, ev) -> {
            doQuickSearch();
            return true;
        });
        qsInput = in;
        GradientDrawable ibg = new GradientDrawable();
        ibg.setColor(0xFF221F1B);
        ibg.setCornerRadius(Ui.dp(this, 22));
        ibg.setStroke(Ui.dp(this, 1), 0x1FFFFFFF);
        in.setBackground(ibg);
        row.addView(in, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        TextView go = new TextView(this);
        go.setText("搜索");
        go.setTextSize(14f);
        go.setTextColor(0xFF1A1712);
        go.setGravity(Gravity.CENTER);
        GradientDrawable gbg = new GradientDrawable();
        gbg.setColor(0xFFE8B44A);
        gbg.setCornerRadius(Ui.dp(this, 22));
        go.setBackground(gbg);
        go.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        go.setOnClickListener(v -> doQuickSearch());
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT);
        glp.leftMargin = Ui.dp(this, 8);
        row.addView(go, glp);
        panel.addView(row, rlp);

        TextView tip = new TextView(this);
        tip.setText("只搜红果，搜到点一下就在这儿播");
        tip.setTextSize(12f);
        tip.setTextColor(0xFF8F867A);
        tip.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 6));
        qsTip = tip;
        panel.addView(tip);

        ScrollView sc = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        sc.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        qsList = list;
        panel.addView(sc, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        plp.leftMargin = Ui.dp(this, 12);
        plp.rightMargin = Ui.dp(this, 12);
        plp.topMargin = Ui.dp(this, 54);
        plp.bottomMargin = Ui.dp(this, 40);
        mask.addView(panel, plp);
        root.addView(mask, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void openQuickSearch() {
        if (qsMask == null) return;
        // 重新挂到最后：保证在控制条/手势层之上，触摸才落得到浮层里
        android.view.ViewParent par = qsMask.getParent();
        if (par instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) par;
            g.removeView(qsMask);
            g.addView(qsMask, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            qsMask.setElevation(Ui.dp(this, 40));
        }
        qsMask.setVisibility(View.VISIBLE);
        qsMask.bringToFront();
        qsBusy = false;
        qsTip.setText("只搜红果，搜到点一下就在这儿播");
        qsMask.postDelayed(() -> {
            if (qsInput == null) return;
            qsInput.requestFocus();
            try {
                android.view.inputmethod.InputMethodManager imm =
                        (android.view.inputmethod.InputMethodManager)
                                getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(qsInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT);
            } catch (Throwable ignored) { }
        }, 160);
    }

    private void hideImeNow() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm == null) return;
            android.view.View v = getCurrentFocus();
            if (v != null) {
                imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
            } else {
                imm.hideSoftInputFromWindow(getWindow().getDecorView().getWindowToken(), 0);
            }
        } catch (Throwable ignored) { }
    }

    void closeQuickSearch() {
        if (qsMask == null) return;
        qsMask.setVisibility(View.GONE);
        qsBusy = false;
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null && qsInput != null) imm.hideSoftInputFromWindow(qsInput.getWindowToken(), 0);
        } catch (Throwable ignored) { }
        if (qsInput != null) qsInput.clearFocus();
    }

    private void doQuickSearch() {
        if (qsInput == null || qsBusy) return;
        String kw = qsInput.getText() == null ? "" : qsInput.getText().toString().trim();
        if (kw.isEmpty()) {
            qsTip.setText("先打个剧名");
            return;
        }
        qsBusy = true;
        qsList.removeAllViews();
        qsTip.setText("正在红果里搜「" + kw + "」…");
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
            if (imm != null) imm.hideSoftInputFromWindow(qsInput.getWindowToken(), 0);
        } catch (Throwable ignored) { }
        RoomWebActivity.js("window.__dfzHgSearch&&window.__dfzHgSearch('" + jsq(kw) + "')");
    }

    void onSearchDone(String json) {
        if (qsMask == null) return;
        qsBusy = false;
        boolean ok = false;
        String kw = "", err = "";
        JSONArray items = null;
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            ok = o.optBoolean("ok", false);
            kw = o.optString("kw", "");
            err = o.optString("error", "");
            items = o.optJSONArray("items");
        } catch (Exception ignored) { }
        Log.d("DFZPLAY", "hgSearch done ok=" + ok + " n=" + (items == null ? 0 : items.length()) + " err=" + err);
        qsList.removeAllViews();
        if (!ok) {
            qsTip.setText("没搜成：" + (err.isEmpty() ? "红果没响应" : err));
            return;
        }
        int n = items == null ? 0 : items.length();
        if (n == 0) {
            qsTip.setText("红果里没有「" + kw + "」，换个词试试");
            return;
        }
        qsTip.setText("红果 " + n + " 部 · 点一部直接在这播");
        for (int i = 0; i < n; i++) {
            JSONObject it = items.optJSONObject(i);
            if (it != null) addQuickRow(it);
        }
    }

    private void addQuickRow(final JSONObject it) {
        final String id = it.optString("id", "");
        final String name = it.optString("name", "");
        final int total = it.optInt("total", 0);
        final String remarks = it.optString("remarks", "");
        if (id.isEmpty() || name.isEmpty()) return;

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(Ui.dp(this, 12), Ui.dp(this, 11), Ui.dp(this, 12), Ui.dp(this, 11));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x0FFFFFFF);
        bg.setCornerRadius(Ui.dp(this, 12));
        row.setBackground(bg);
        row.setClickable(true);

        TextView t = new TextView(this);
        t.setText(name);
        t.setTextSize(14f);
        t.setTextColor(0xFFF4EEE2);
        t.setSingleLine(true);
        t.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(t);

        TextView sub = new TextView(this);
        StringBuilder sb = new StringBuilder();
        if (total > 0) sb.append("全").append(total).append("集");
        if (!remarks.isEmpty()) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append(remarks);
        }
        if (sb.length() == 0) sb.append("红果短剧");
        sub.setText(sb.toString());
        sub.setTextSize(11f);
        sub.setTextColor(0xFF8F867A);
        sub.setPadding(0, Ui.dp(this, 3), 0, 0);
        sub.setSingleLine(true);
        row.addView(sub);

        row.setOnClickListener(v -> startQuickPick(id, name, Math.max(total, 0)));
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = Ui.dp(this, 8);
        qsList.addView(row, rlp);
    }

    private void startQuickPick(String id, String name, int total) {
        if (qsBusy) return;
        qsBusy = true;
        qsPickPending = true;
        qsTip.setText("正在接入《" + name + "》…");
        Log.d("DFZPLAY", "hgSearch pick id=" + id);
        RoomWebActivity.js("window.__dfzHgPick&&window.__dfzHgPick('" + jsq(id) + "','"
                + jsq(name) + "'," + total + ")");
    }

    void onSearchPick(String json) {
        boolean ok = false;
        String err = "";
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            ok = o.optBoolean("ok", false);
            err = o.optString("error", "");
        } catch (Exception ignored) { }
        Log.d("DFZPLAY", "hgSearch pickBack ok=" + ok + " err=" + err);
        if (ok) {
            if (qsTip != null) qsTip.setText("开播…");
            return;
        }
        qsBusy = false;
        qsPickPending = false;
        if (qsTip != null) qsTip.setText("这部接不上：" + (err.isEmpty() ? "换个片试试" : err));
    }

    static void pushFeedCard(final int idx, final String json) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.onFeedCard(idx, json); }
        });
    }

    /** 换剧时把上一部预下来的下一集/上一集/缓存全丢掉（它们指向另一部剧）。 */
    private void clearEpCache() {
        nextUrl = null; nextSub = ""; prevUrl = null; prevSub = "";
        epCache.clear(); epCacheSub.clear();
        prefetchFired = false;
    }

    private void feedFav() {
        android.util.Log.d("DFZPLAY", "feedFav id=" + feedId);
        if (feedId.isEmpty()) return;
        RoomWebActivity.js("window.__vodFeedFav&&window.__vodFeedFav('" + feedId + "')");
    }

    private void feedNope() {
        if (feedId.isEmpty()) return;
        android.util.Log.d("DFZPLAY", "feedNope id=" + feedId);
        // 不感兴趣也立刻翻页：让网页只记 skip（不动队列下标），下一部该备的照备
        RoomWebActivity.js("window.__vodFeedNope&&window.__vodFeedNope('" + feedId + "')");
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
        // 老接口（网页只推「下一部」）：落到卡片队列的下一格，统一走新逻辑
        JSONObject o = new JSONObject();
        try {
            o.put("id", id == null ? "" : id);
            o.put("title", t == null ? "" : t);
            o.put("blurb", b == null ? "" : b);
            o.put("total", tot);
            if (url != null && !url.isEmpty()) o.put("url", url);
        } catch (Exception ignored) { }
        onFeedCard(feedIndex + 1, o.toString());
    }

    /** 第二部（下下部）到货：直接进第二格；第一格还空就先顶上。 */
    void onFeedNext2(final String url, final String t, final String b, final int tot, final String id) {
        if (url == null || url.isEmpty()) return;
        JSONObject o = new JSONObject();
        try {
            o.put("id", id == null ? "" : id);
            o.put("title", t == null ? "" : t);
            o.put("blurb", b == null ? "" : b);
            o.put("total", tot);
            o.put("url", url);
        } catch (Exception ignored) { }
        onFeedCard(feedIndex + 2, o.toString());
    }

    static void pushFeedNext2(final String url, final String t, final String b, final int tot, final String id) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() { public void run() { a.onFeedNext2(url, t, b, tot, id); } });
    }

    static void pushFeedNext(final String url, final String t, final String b, final int tot, final String id) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null || url == null || url.isEmpty()) return;
        a.runOnUiThread(new Runnable() { public void run() { a.onFeedNext(url, t, b, tot, id); } });
    }

    static void pushDanmaku(final String json) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() { public void run() { a.onDanmaku(json); } });
    }

    void onDanmaku(String json) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(json == null ? "{}" : json);
            org.json.JSONArray arr = o.optJSONArray("items");
            java.util.ArrayList<Integer> ts = new java.util.ArrayList<>();
            java.util.ArrayList<String> xs = new java.util.ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    org.json.JSONObject it = arr.optJSONObject(i);
                    if (it == null) continue;
                    String tx = it.optString("x", "");
                    if (tx == null || tx.isEmpty()) continue;
                    ts.add(it.optInt("t", 0));
                    xs.add(tx);
                }
            }
            if (dmView != null) dmView.setData(ts, xs);
            plog("danmaku n=" + ts.size());
        } catch (Throwable e) {
            plog("danmaku bad " + e.getMessage());
        }
    }

    static void pushFeedFav(final boolean on) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() { public void run() { a.setFeedFav(on); } });
    }

    /** 网页把当前剧的同系列推过来。刷剧播放器只认 fid 对得上的那一份。 */
    static void pushSeries(final String fid, final String json) {
        final VideoActivity a = CUR == null ? null : CUR.get();
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            public void run() { a.onSeriesJson(fid, json); }
        });
    }

    /** 全屏：横屏源转横屏；竖屏源就地铺满竖屏，别塞进横屏里一堆黑边 */
    private void toFullscreen() {
        boolean vertical = vw > 0 && vh > 0 && vw < vh;
        if (!vertical) { toLandscape(); return; }
        bareFull = true;
        portrait = true;
        rotated = true;
        if (pPanel != null) pPanel.setVisibility(View.GONE);
        if (ratePanel != null) ratePanel.setVisibility(View.GONE);
        if (headBox != null) headBox.setVisibility(View.GONE);
        if (barBox != null) barBox.setVisibility(View.GONE);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        hideFeedChrome(true);
        if (fbFullExit != null) {
            fbFullExit.setVisibility(View.VISIBLE);
            fbFullExit.bringToFront();
        }
        fit();
        ui.postDelayed(this::fit, 240);
        ui.postDelayed(this::fit, 520);
        if (ctl != null) ui.postDelayed(new Runnable() { public void run() { ctl.show(); } }, 320);
        RoomWebActivity.js("window.__vodLandUser&&window.__vodLandUser()");
    }

    /** 竖屏全屏退出：把刷剧那套 UI 原样摆回来，画面接着放。 */
    private void exitFullBare() {
        if (!bareFull) return;
        bareFull = false;
        if (fbFullExit != null) fbFullExit.setVisibility(View.GONE);
        hideFeedChrome(false);
        if (ctl != null) ctl.hideNow();
        fit();
        ui.postDelayed(this::fit, 220);
        ui.postDelayed(new Runnable() {
            public void run() {
                fit();
                placeFeedInfo();
                alignRail();
            }
        }, 420);
    }

    /** 竖屏壳子那几块（顶栏/动作栏/信息块/底部入口/三栏）一起收放。 */
    private void hideFeedChrome(boolean hide) {
        int v = hide ? View.GONE : View.VISIBLE;
        if (fbTop != null) fbTop.setVisibility(v);
        if (fbRail != null) fbRail.setVisibility(v);
        if (fbBottom != null) fbBottom.setVisibility(v);
        if (fbFoot != null) fbFoot.setVisibility(v);
        // 底部「首页/搜索/我的」只有在刷剧壳子里才属于这一层；从详情页进来别把它带出来
        if (bottomNavBox != null) bottomNavBox.setVisibility(hide ? View.GONE
                : (feedMode ? View.VISIBLE : View.GONE));
        // 遮罩也要跟着走：全屏时它把画面底部压成灰黑，正好盖住烧录字幕
        if (fbScrim != null) fbScrim.setVisibility(v);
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
        if (fbScrim != null) fbScrim.setVisibility(View.GONE);
        if (bottomNavBox != null) bottomNavBox.setVisibility(View.GONE);
        if (bottomNav != null) bottomNav.setVisibility(View.GONE);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        refreshBar();
        if (headBox != null) headBox.setVisibility(View.VISIBLE);
        if (barBox != null) barBox.setVisibility(View.VISIBLE);
        ui.postDelayed(this::fit, 260);
        // 转过去先把控制条亮一下，让人知道进度、下一集在哪（3 秒后自己收）
        if (ctl != null) ui.postDelayed(new Runnable() { public void run() { ctl.show(); } }, 320);
        RoomWebActivity.js("window.__vodLandUser&&window.__vodLandUser()");
    }

    /** 顶栏分类标签：选中的那颗填珊瑚色，跟网页那两颗一致。 */
    private TextView kindChip(String label, final String k) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(11.5f);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 10), 0, Ui.dp(this, 10), 0);
        t.setOnClickListener(v -> {
            // 漫剧那边红果还没有片源：点一下只解释，不切
            if ("comic".equals(k)) {
                android.widget.Toast.makeText(this, "漫剧这边红果还没给片源，先看真人剧",
                        android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            if (k.equals(feedKind)) return;
            feedKind = k;
            paintKindChips();
            // 换类的活（重排队列、补漫剧）在网页那层做，做完它自己再起播
            RoomWebActivity.js("try{window.__dfzKind('" + k + "')}catch(e){}");
            finish();
        });
        return t;
    }

    private void paintKindChips() {
        paintKindChip(kindLive, "live".equals(feedKind));
        paintKindChip(kindComic, "comic".equals(feedKind));
    }

    private void paintKindChip(TextView t, boolean on) {
        if (t == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(Ui.dp(this, 14));
        if (on) {
            bg.setColor(0xFFF2703A);
            t.setTextColor(0xFFFFFFFF);
            t.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        } else {
            bg.setColor(0x59000000);
            bg.setStroke(Ui.dp(this, 1), 0x33FFFFFF);
            t.setTextColor(0xFFF0E9DE);
            t.setTypeface(android.graphics.Typeface.DEFAULT);
        }
        t.setBackground(bg);
    }

    private TextView pill(String text, View.OnClickListener l) {        TextView t = new TextView(this);
        t.setText(text);
        t.setTextColor(0xE6FFFFFF);
        t.setTextSize(11.5f);
        t.setPadding(Ui.dp(this, 11), Ui.dp(this, 5), Ui.dp(this, 11), Ui.dp(this, 5));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x8C000000);
        bg.setCornerRadius(Ui.dp(this, 12));
        bg.setStroke(Ui.dp(this, 1), 0x1FFFFFFF);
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

    /** 本机解密流（127.0.0.1）和本地文件不算外网流量；其余 http(s) 才受仅 Wi‑Fi 限制。 */
    private boolean isRemoteUri(Uri u) {
        if (u == null) return false;
        String scheme = u.getScheme();
        if ("file".equals(scheme) || "content".equals(scheme)) return false;
        String host = u.getHost();
        if ("127.0.0.1".equals(host) || "localhost".equals(host)) return false;
        return true;
    }

    /**
     * 起播：解密好的文件就在本机，优先直接放文件。
     * 走 http 会让系统解析器切到「流式」分支，小米 Android 10 的 libmmparser
     * 在流式分支解析带 colr 的 mp4 会 SIGSEGV（media.extractor 直接死，
     * 播放器整屏白、既没有 prepared 也没有 error）。
     */
    private void playSrc(android.net.Uri u) {
        if (u == null) return;
        if (isRemoteUri(u) && !NetPolicy.allowed(this)) {
            Toast.makeText(this, "已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi，已拦截播放",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        // 换集先把上一条真正播过的流删掉：边下边播会落整集，不删就会越攒越多。
        try {
            String old = appliedUri == null ? null : appliedUri.toString();
            if (old != null && !old.equals(u.toString())) HgApi.dropWhenDone(old);
        } catch (Throwable ignored) { }
        appliedUri = u;
        try {
            java.io.File f = HgApi.localFileOf(u.toString());
            // ★ 必须用 file:// 的 Uri：直接 setVideoPath 一个裸绝对路径，VideoView
            //   会当成 content Uri 去问 ContentResolver，报
            //   「No content provider: /data/user/0/.../cache/hg/xxx.mp4」，播放器再不出声。
            if (f != null) {
                plog("src file=" + f.getAbsolutePath() + " size=" + f.length() + " url=" + u);
                video.setVideoURI(android.net.Uri.fromFile(f));
                return;
            }
        } catch (Throwable ignored) { }
        try { video.setVideoURI(u); } catch (Throwable ignored) { }
    }

    private void plog(String s) {
        Log.d("DFZPLAY", s + " | idx=" + index + "/" + total
                + " next=" + (nextUrl != null) + " prev=" + (prevUrl != null)
                + " pendN=" + pendingNext + " pendP=" + pendingPrev);
    }


    /* ───────── 倍速 ───────── */

    /** 右侧动作栏那格只有 ~40dp 宽，「1.75」这种长文本会被裁，缩成一位小数/整数 */
    private static String fmtRateShort(float r) {
        if (Math.abs(r - Math.round(r)) < 0.01f) return String.valueOf(Math.round(r));
        return String.format(java.util.Locale.US, "%.1f", r);
    }

    private static String fmtRate(float r) {
        r = Math.round(r * 100f) / 100f;
        if (Math.abs(r - Math.round(r)) < 0.01f) return Math.round(r) + "×";
        String t = (Math.abs(r * 10f - Math.round(r * 10f)) < 0.01f)
                ? String.format(java.util.Locale.US, "%.1f", r)
                : String.format(java.util.Locale.US, "%.2f", r);
        return t + "×";
    }

    private void toggleRatePanel() {
        if (portrait && rateV != null) {
            // 竖屏：贴在「倍速」按钮边上，上下滑调
            if (rateV.getVisibility() == View.VISIBLE) { rateV.setVisibility(View.GONE); return; }
            showRateV();
            return;
        }
        if (ratePanel == null) return;
        boolean show = ratePanel.getVisibility() != View.VISIBLE;
        ratePanel.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) showRateSelected();
    }

    /** 让倍速浮层贴着右侧那个「1× / 倍速」按钮出现，别飘到屏幕顶上。 */
    private void showRateV() {
        if (rateV == null) return;
        if (rateVVal != null) rateVVal.setText(fmtRate(rate));
        if (rateHoldVal != null) rateHoldVal.setText("长按 " + fmtRateShort(holdRate) + "×");
        if (rateRail != null) rateRail.setRate(rate);
        rateV.setVisibility(View.VISIBLE);
        rateV.setAlpha(0f);
        rateV.animate().alpha(1f).setDuration(110).start();
        placeRateV();
        // 动作栏刚换过版式时坐标还在旧位置，等一帧再贴一次
        rateV.postDelayed(new Runnable() { public void run() { placeRateV(); } }, 80);
        ui.removeCallbacks(rateVHide);
        ui.postDelayed(rateVHide, 3200);
    }

    /** 红果弹幕：位置全由播放器毫秒驱动，暂停就停住，拖进度会重排。 */
    private class DanmakuView extends View {
        private final java.util.ArrayList<Integer> tms = new java.util.ArrayList<>();
        private final java.util.ArrayList<String> texts = new java.util.ArrayList<>();
        private final java.util.ArrayList<Fly> flying = new java.util.ArrayList<>();
        private final android.graphics.Paint paint = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        private final float[] laneEnd = new float[10];
        private int cursor = 0, lastPos = -1, firePos = -100000;
        private final float laneH, textPx;
        private static final int DUR = 8000;

        final class Fly { String s; int born; float x, w; int lane; }

        DanmakuView(android.content.Context c) {
            super(c);
            textPx = Ui.dp(c, 12.5f);
            paint.setTextSize(textPx);
            paint.setColor(0xF2FFFFFF);
            paint.setShadowLayer(Ui.dp(c, 2), 0, Ui.dp(c, 1), 0xCC000000);
            laneH = Ui.dp(c, 31);
            java.util.Arrays.fill(laneEnd, -1e9f);
        }

        void setData(java.util.List<Integer> t, java.util.List<String> s) {
            tms.clear(); texts.clear(); flying.clear();
            tms.addAll(t); texts.addAll(s);
            cursor = 0; lastPos = -1;
            java.util.Arrays.fill(laneEnd, -1e9f);
            invalidate();
        }

        int count() { return tms.size(); }
        int timeAt(int i) { return i >= 0 && i < tms.size() ? tms.get(i) : 0; }
        String textAt(int i) { return i >= 0 && i < texts.size() ? texts.get(i) : ""; }

        void clearAll() {
            tms.clear(); texts.clear(); flying.clear();
            cursor = 0; lastPos = -1;
            java.util.Arrays.fill(laneEnd, -1e9f);
            invalidate();
        }

        private int lanes() {
            int n = (int) ((getHeight() - Ui.dp(getContext(), 8)) / laneH);
            return Math.max(2, Math.min(10, n));
        }

        private float laneTop(int lane) {
            return Ui.dp(getContext(), 8) + lane * laneH + textPx;
        }

        private void launch(String s, int t) {
            if (s == null || s.isEmpty() || getWidth() <= 0) return;
            String txt = s.length() > 42 ? s.substring(0, 42) : s;
            int n = lanes();
            int pick = -1;
            float minEnd = Float.MAX_VALUE;
            float gap = Ui.dp(getContext(), 36);
            for (int i = 0; i < n; i++) {
                if (laneEnd[i] < getWidth() - gap && laneEnd[i] < minEnd) { minEnd = laneEnd[i]; pick = i; }
            }
            if (pick < 0) return;    // 这一瞬太挤，丢掉比叠字好看
            Fly f = new Fly();
            f.s = txt;
            f.born = t;
            f.w = paint.measureText(txt);
            f.lane = pick;
            f.x = getWidth();
            laneEnd[pick] = getWidth() + f.w;
            flying.add(f);
        }

        @Override protected void onDraw(android.graphics.Canvas c) {
            if (video == null || getWidth() <= 0) return;
            if (!dmOn) return;
            int pos;
            try { pos = video.getCurrentPosition(); } catch (Throwable e) { return; }
            // 拖进度 / 换集：重新对齐
            if (pos < lastPos - 800 || pos > lastPos + 6000) {
                flying.clear();
                java.util.Arrays.fill(laneEnd, -1e9f);
                cursor = 0;
                while (cursor < tms.size() && tms.get(cursor) < pos) cursor++;
            }
            lastPos = pos;
            // 弹幕要「飘得动」而不是「糊一层」：同屏最多 7 条，一帧最多放 3 条
            int fired = 0;
            while (cursor < tms.size() && tms.get(cursor) <= pos) {
                int t = tms.get(cursor);
                // t<1s 那批是「整集评论」，不是带时间轴的弹幕，别在片头糊满屏
                if (t >= 1000 && t >= pos - 500 && fired < 3 && flying.size() < 7) {
                    launch(texts.get(cursor), t);
                    fired++;
                }
                cursor++;
            }
            float W = getWidth();
            for (int i = flying.size() - 1; i >= 0; i--) {
                Fly f = flying.get(i);
                float prog = (pos - f.born) / (float) DUR;
                if (prog >= 1f) { flying.remove(i); continue; }
                f.x = W - prog * (W + f.w);
            }
            java.util.Arrays.fill(laneEnd, -1e9f);
            for (Fly f : flying) laneEnd[f.lane] = Math.max(laneEnd[f.lane], f.x + f.w);
            for (Fly f : flying) c.drawText(f.s, f.x, laneTop(f.lane), paint);
            if (!flying.isEmpty() || (video != null && video.isPlaying())) postInvalidateOnAnimation();
        }
    }

    private void placeRateV() {
        if (rateV == null || rateV.getVisibility() != View.VISIBLE) return;
        if (fbRail == null || railRateBlk == null) return;
        // 用窗口坐标算，别用父子层级坐标：之前那套在刷剧页会把浮层顶到「收藏」那一排
        int[] rootLoc = new int[2], blockLoc = new int[2];
        View rootView = (View) rateV.getParent();
        rootView.getLocationInWindow(rootLoc);
        railRateBlk.getLocationInWindow(blockLoc);
        rateV.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int h = rateV.getMeasuredHeight();
        int blockTop = blockLoc[1] - rootLoc[1];
        int blockBottom = blockTop + railRateBlk.getHeight();
        int blockRight = blockLoc[0] - rootLoc[0] + railRateBlk.getWidth();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) rateV.getLayoutParams();
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.rightMargin = Math.max(Ui.dp(this, 6), rootView.getWidth() - blockRight + Ui.dp(this, 2));
        int top = blockTop - h;
        if (top < statusBarH() + Ui.dp(this, 54)) top = blockBottom + Ui.dp(this, 6);
        lp.topMargin = top;
        rateV.setLayoutParams(lp);
        rateV.bringToFront();
        final int blockTopFinal = blockTop;
        rateV.post(new Runnable() {
            public void run() {
                if (rateV == null || rateV.getVisibility() != View.VISIBLE) return;
                int ah = rateV.getHeight();
                if (ah <= 0) return;
                FrameLayout.LayoutParams l2 = (FrameLayout.LayoutParams) rateV.getLayoutParams();
                l2.topMargin = Math.max(statusBarH() + Ui.dp(VideoActivity.this, 54), blockTopFinal - ah + Ui.dp(VideoActivity.this, 14));
                rateV.setLayoutParams(l2);
                rateV.bringToFront();
            }
        });
        android.util.Log.d("DFZPLAY", "placeRateV top=" + lp.topMargin + " right=" + lp.rightMargin
                + " blockTop=" + blockTop + " blockH=" + railRateBlk.getHeight() + " h=" + h);
    }

    private void showRateSelected() {
        if (rateBtn != null) rateBtn.setText(fmtRate(rate));
        if (rateBar != null) {
            int p = Math.round((rate - 0.5f) / 0.25f);
            if (p < 0) p = 0;
            if (p > rateBar.getMax()) p = rateBar.getMax();
            rateBar.setProgress(p);
        }
        if (rateVVal != null) rateVVal.setText(fmtRate(rate));
        if (rateRail != null) rateRail.setRate(rate);
        if (rateLabel != null) rateLabel.setText("倍速 " + fmtRate(rate));
    }

    /** 真正改播放速度。MediaPlayer 的 setPlaybackParams 会把暂停的拉起来，所以先记住状态。 */
    private void setRate(float r) {
        r = Math.round(r * 20f) / 20f;      // 0.05× 连续可调
        if (r < 0.25f) r = 0.25f;
        if (r > 6f) r = 6f;
        rate = r;
        LAST_RATE = r;
        try { getSharedPreferences("dfz", 0).edit().putFloat("vod_rate_v2", r).apply(); } catch (Throwable ignored) { }
        if (rateBtn != null) rateBtn.setText(fmtRate(r));
        if (rateLabel != null) rateLabel.setText("倍速 " + fmtRate(r));
        if (rateVVal != null) rateVVal.setText(fmtRate(r));
        if (rateRail != null) rateRail.setRate(r);
        if (fbRateIcon != null) fbRateIcon.setText(fmtRateShort(r));
        if (video == null) return;
        try {
            video.setSpeed(r);
        } catch (Throwable ignored) { }
    }

    /* ───────── 手势 ───────── */

    private int[] screenPx() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        return new int[]{dm.widthPixels, dm.heightPixels};
    }

    private TextView glyph = null;
    private final Runnable hideGlyph = new Runnable() {
        public void run() { if (glyph != null) glyph.setVisibility(View.GONE); }
    };

    /** 暂停/继续时中间闪一下，别让人以为卡住了。 */
    private void flashGlyph(String s) {
        if (glyph == null) {
            glyph = new TextView(this);
            // 抖音那种「一串白图标」的感觉，不垫圆底，免得在亮画面上糊成一团
            glyph.setTextSize(30f);
            glyph.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            glyph.setTextColor(0xF7FFFFFF);
            glyph.setShadowLayer(12, 0, 2, 0xCC000000);
            glyph.setGravity(Gravity.CENTER);
            FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(Ui.dp(this, 74), Ui.dp(this, 74));
            lp.gravity = Gravity.CENTER;
            glyph.setLayoutParams(lp);
            glyph.setVisibility(View.GONE);
            if (rootBox != null) rootBox.addView(glyph);
        }
        glyph.setText(s);
        glyph.setVisibility(View.VISIBLE);
        glyph.setAlpha(0.9f);
        ui.removeCallbacks(hideGlyph);
        ui.postDelayed(hideGlyph, 520);
    }

    /** 保证画面真的亮着：声音在放但 alpha 还停在 0 时，把它拉回来。 */
    private void ensureVideoVisible() {
        try {
            if (isFinishing() || video == null) return;
            if (phBox != null && phBox.getVisibility() == View.VISIBLE) return;
            if (video.isPlaying() && video.getAlpha() < 0.99f) {
                video.animate().cancel();
                video.animate().alpha(1f).setDuration(150).start();
                plog("ensure visible alpha=" + video.getAlpha());
            }
        } catch (Throwable ignored) { }
    }

    private void showHint(String s) {
        if (hint == null) return;
        // 占位页在的时候别弹悬浮提示：会和封面上的剧名叠在一起。
        // 把话写进占位页自己的说明行，位置永远是对的。
        if (phBox != null && phBox.getVisibility() == View.VISIBLE) {
            if (phTip != null) phTip.setText(s);
            return;
        }
        hint.setText(s);
        hint.setVisibility(View.VISIBLE);
        ui.removeCallbacks(hideHintRun);
    }

    private final Runnable hideHintRun = new Runnable() {
        public void run() { if (hint != null) hint.setVisibility(View.GONE); }
    };

    private void markPlayStart() { playStartedAt = System.currentTimeMillis(); }

    private void hideHintNow() {
        ui.removeCallbacks(hideHintRun);
        if (hint != null) hint.setVisibility(View.GONE);
    }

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
            holdStart = holdRate;
            holdY0 = (int) gy;
            holdDragged = false;
            float boost = Math.max(holdRate, rateBeforeHold);
            setRate(boost);
            showHint(fmtRate(boost) + " 加速中 · 上下滑调，松手保存");
        }
    };

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        // 评论面板开着：整块交给面板自己处理（列表滚动、点条目跳转、点空白关闭），
        // 别让播放器那套上滑换剧/单击暂停把事件吃掉
        // 搜索浮层开着：整块交给浮层自己处理（输入框、结果列表、关闭），
        // 别让播放器那套「上滑换剧/单击暂停」把 DOWN 抢走（抢走就等于点不动）
        if (qsMask != null && qsMask.getVisibility() == View.VISIBLE) return super.dispatchTouchEvent(ev);
        if (cmPanel != null) return super.dispatchTouchEvent(ev);
        if (seriesSheet != null) return super.dispatchTouchEvent(ev);
        // 本集彻底接不上时，「重试本集 / 下一集」必须真的能点。
        // 以前这里被播放器手势层整块吞掉，按钮看得见、点不动 —— 用户只能干看着。
        if (phActions != null && phActions.getVisibility() == View.VISIBLE) return super.dispatchTouchEvent(ev);
        int act = ev.getActionMasked();
        int[] scr = screenPx();
        // 底部那一条属于系统手势区（上滑回桌面/多任务）。手指从这儿开始时整段放行，
        // 不再当成「上滑换集」，否则退出 App 的同时视频也跟着滑。
        if (gEdgeDown) {
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) gEdgeDown = false;
            return super.dispatchTouchEvent(ev);
        }
        if (act == MotionEvent.ACTION_DOWN) {
            if (ev.getY() >= scr[1] - Ui.dp(this, 44)) {
                gEdgeDown = true;
                gMode = 0;
                gSkip = false;
                ui.removeCallbacks(holdRun);
                return super.dispatchTouchEvent(ev);
            }
            gx = ev.getX();
            gy = ev.getY();
            gSkip = false;
            // 倍速那一格先单独接住：上下滑只调速，绝不能同时把视频翻页
            if (rateZoneHit(ev)) {
                gSkip = false;
                gRateY0 = ev.getRawY();
                gRateStart = rate;
                rateVDragging = true;
                ui.removeCallbacks(rateVHide);
                showRateV();
                if (rateHoldHit(ev)) {
                    gMode = 7;
                    holdStart = holdRate;
                    holdY0 = (int) ev.getY();
                } else {
                    gMode = 6;
                }
                return true;
            }
            // 顶栏按钮、右侧动作栏、底部信息块的点击照常交给子 View，别把点击吃掉
            // （只认真正的按钮，别整片区域都吞掉，不然画面下半截就滑不动了）
            if (hit(ctl, ev) || hit(ratePanel, ev) || hit(rateV, ev) || hit(barBox, ev) || hit(pPanel, ev) || hit(headBox, ev)
                    || hit(fbMenu, ev) || hit(fbClose, ev) || hit(fbFull, ev) || hit(fbMine, ev)
                    // 顶栏那两颗分类标签也要放行：不在白名单里的话点击会被手势层吃掉，
                    // 表现就是「标签看得见、点下去没反应」
                    || hit(kindLive, ev) || hit(kindComic, ev)
                    || hit(fbTitleRow, ev) || hit(fbSeriesBar, ev) || hit(seriesHit, ev)
                    || hit(fbEntry, ev) || hit(fbFoot, ev) || hit(fbFullExit, ev)
                    || hit(fbRail, ev) || hit(bottomNav, ev)) {
                // 点击照旧交给子 View（顶栏、右侧栏、底部「观看完整短剧」都还能点）；
                // 但手指一旦滑起来，就在 MOVE 里发 CANCEL 把它撤掉，改由自己翻页。
                // 以前直接放行到底 → 按在这条上往上滑，整段手势被它吃掉，翻不了页。
                gSkip = true;
                ui.removeCallbacks(holdRun);
                super.dispatchTouchEvent(ev);
                return true;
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
        if (gMode == 6) {
            if (act == MotionEvent.ACTION_MOVE) {
                rateFromDrag(ev.getRawY() - gRateY0);
                ui.removeCallbacks(rateVHide);
                ui.postDelayed(rateVHide, 1800);
                return true;
            }
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                gMode = 0;
                rateVDragging = false;
                ui.removeCallbacks(rateVHide);
                ui.postDelayed(rateVHide, 1500);
                showHint("倍速 " + fmtRate(rate));
                return true;
            }
        }
        if (gMode == 7) {
            if (act == MotionEvent.ACTION_UP || act == MotionEvent.ACTION_CANCEL) {
                gMode = 0;
                rateVDragging = false;
                try { getSharedPreferences("dfz", 0).edit().putFloat("vod_hold_rate", holdRate).apply(); } catch (Throwable ignored) { }
                ui.removeCallbacks(rateVHide);
                ui.postDelayed(rateVHide, 1500);
                showHint("长按加速 " + fmtRate(holdRate) + " 已记住");
                return true;
            }
        }
        if (act == MotionEvent.ACTION_MOVE && gSkip) {
            // 按在按钮/信息块上又滑起来了：先把这个按压撤掉（CANCEL），
            // 再由下面的滑动逻辑接管，翻页/调进度都不受影响。
            float adx = Math.abs(ev.getX() - gx), ady = Math.abs(ev.getY() - gy);
            if (ady > Ui.dp(this, 22) || (adx > Ui.dp(this, 16) && adx > ady * 1.15f)) {
                MotionEvent c = MotionEvent.obtain(ev);
                c.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(c);
                c.recycle();
                gSkip = false;
                gT0 = System.currentTimeMillis();
                try { gStartPos = video.getCurrentPosition(); } catch (Throwable ignored) { }
                gPreview = gStartPos;
            } else {
                super.dispatchTouchEvent(ev);
                return true;
            }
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
            if (gMode == 7) {
                // 浮层里「长按 2×」这一行：上下滑直接改长按加速档
                float hdy = ev.getY() - holdY0;
                float r = holdStart - hdy / Ui.dp(this, 28);
                if (Math.abs(r - holdRate) > 0.01f) {
                    setHoldRate(r);
                    showHint("长按加速 " + fmtRate(holdRate));
                }
                return true;
            }
            if (gMode == 4) {
                // 长按加速不是死档：按住后上下滑实时调倍率，松手把这一档记住
                float hdy = ev.getY() - holdY0;
                float r = holdStart - hdy / Ui.dp(this, 55);
                r = Math.round(r * 10f) / 10f;
                if (r < 1.2f) r = 1.2f;
                if (r > 6f) r = 6f;
                if (Math.abs(r - holdRate) > 0.001f) {
                    holdRate = r;
                    holdDragged = true;
                    setRate(r);
                    showHint(fmtRate(r) + " 加速中 · 上下滑调");
                }
                return true;
            }
            return super.dispatchTouchEvent(ev);
        }
        if (act == MotionEvent.ACTION_UP) {
            ui.removeCallbacks(holdRun);
            long dt = System.currentTimeMillis() - gT0;
            // 快速甩手时 MOVE 可能只来一两帧，甚至一帧都没到就 UP 了。
            // 这里按「松手位移」补一次判定，保证一次滑动 = 一次翻页，绝不丢。
            float mdx = ev.getX() - gx, mdy = ev.getY() - gy;
            if (Math.abs(mdy) > Ui.dp(this, 40) && Math.abs(mdy) > Math.abs(mdx) * 1.15f) {
                if (gMode == 0 || gMode == 2) { gMode = 5; gSkip = false; }
            } else if (Math.abs(mdx) > Ui.dp(this, 40) && Math.abs(mdx) > Math.abs(mdy) * 1.15f) {
                if (gMode == 0) { gMode = 1; gSkip = false; }
            }
            if (gSkip && gMode == 0) {
                // 就是点在按钮/信息块上：原样交给子 View，不要当成「点画面暂停」
                gSkip = false;
                super.dispatchTouchEvent(ev);
                return true;
            }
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
                if (holdDragged) {
                    try { getSharedPreferences("dfz", 0).edit().putFloat("vod_hold_rate", holdRate).apply(); } catch (Throwable ignored) { }
                    showHint("长按加速已设为 " + fmtRate(holdRate));
                }
                holdDragged = false;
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
                        // 下一部/下一集还没备好：先弹回去，同时催网页去备，备好了自己翻过去
                        if (feedMode) {
                            pendingFeedNext = true;
                            showHint("下一部马上来…");
                            hideHintSoon();
                            RoomWebActivity.js("window.__vodFeedNeedNext&&window.__vodFeedNeedNext('" + feedId + "')");
                        } else if (index + 1 < total) {
                            // 下一集还在路上：先挂起，到货自己翻页，别让人滑了个寂寞
                            pendingNext = true;
                            showHint("下一集马上来…");
                            hideHintSoon();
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
                if (portrait) {
                    // 竖屏壳子按抖音手感：点一下就是暂停/继续。
                    // 不再把那条横屏控制条叫出来 —— 它会压在剧名和简介上。
                    gMode = 0;
                    if (video.isPlaying()) { video.pause(); showHint("⏸ 已暂停"); }
                    else { video.start(); showHint("▶ 播放"); }
                    hideHintSoon();
                    return true;
                }
                long now = System.currentTimeMillis();
                if (now - lastTap < 340) {   // 横屏：双击暂停/继续
                    lastTap = 0;
                    gMode = 0;
                    if (video.isPlaying()) { video.pause(); showHint("⏸ 已暂停"); }
                    else { video.start(); showHint("▶ 播放"); }
                    hideHintSoon();
                    return true;
                }
                lastTap = now;
                toggleControls();            // 横屏：单击把进度条叫出来/收回去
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

    /** 浮层底部「长按 2×」这一行：上下滑调长按加速倍率，不碰正常倍速 */
    private boolean rateHoldHit(MotionEvent ev) {
        if (rateHoldVal == null || rateHoldVal.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        rateHoldVal.getLocationInWindow(loc);
        int pad = Ui.dp(this, 10);
        return ev.getX() >= loc[0] - pad && ev.getX() <= loc[0] + rateHoldVal.getWidth() + pad
                && ev.getY() >= loc[1] - pad && ev.getY() <= loc[1] + rateHoldVal.getHeight() + pad;
    }

    private void setHoldRate(float r) {
        r = Math.round(r * 10f) / 10f;
        if (r < 1.2f) r = 1.2f;
        if (r > 6f) r = 6f;
        holdRate = r;
        if (rateHoldVal != null) rateHoldVal.setText("长按 " + fmtRateShort(r) + "×");
    }

    /** 倍速手势区：竖屏右侧「倍速」那一格，以及浮层弹出后右边缘那一条。
     *  以前点开浮层再去滑，手指偏一点就落回画面，滑的是「换一集」而不是速度 —— 用户反馈的
     *  「倍速和视频滑动同时发生」就是这么来的。现在这块区域整段吃掉竖直手势。 */
    private boolean rateZoneHit(MotionEvent ev) {
        if (!portrait) return false;
        float x = ev.getX(), y = ev.getY();
        int[] scr = screenPx();
        int w = scr[0];
        if (rateV != null && rateV.getVisibility() == View.VISIBLE) {
            if (x > w - Ui.dp(this, 150)) return true;      // 浮层开着：右侧一条都属于调速
        }
        if (railRateBlk == null || railRateBlk.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        railRateBlk.getLocationInWindow(loc);
        int pad = Ui.dp(this, 16);
        return x >= loc[0] - pad && x <= loc[0] + railRateBlk.getWidth() + Ui.dp(this, 10)
                && y >= loc[1] - pad && y <= loc[1] + railRateBlk.getHeight() + pad;
    }

    /** 按竖直位移换算倍速：往上 = 快，0.05× 连续，范围 0.5×~6× */
    private void rateFromDrag(float dyPx) {
        float r = gRateStart - dyPx / Ui.dp(this, 22) * 0.25f;
        r = Math.round(r * 20f) / 20f;
        if (r < 0.5f) r = 0.5f;
        if (r > 6f) r = 6f;
        if (Math.abs(r - rate) > 0.001f) setRate(r);
        if (rateVVal != null) rateVVal.setText(fmtRate(rate));
    }

    /** 单击屏幕：进度条跟着显/隐，顶上的按钮一起走。 */
    private void toggleControls() {
        if (ctl == null) return;
        // 刷剧页底部那条细进度条一直显着，单击就按抖音的手感暂停/继续。
        // 但一进全屏（横屏）就不许再这么办：那儿单击是「把控制条叫出来」，
        // 暂停留给双击，否则点一下画面黑着停住、进度条还不出来，等于没法用。
        if (ctl.shown) ctl.hide(); else ctl.show();
        final boolean show = ctl.shown;
        boolean land = getResources().getConfiguration().orientation
                == Configuration.ORIENTATION_LANDSCAPE;
        // 竖屏壳子里不摆横屏那两条；但手机转成横屏后，单击必须能把进度条叫出来
        if (portrait && !land) return;
        if (headBox != null) headBox.setVisibility(show ? View.VISIBLE : View.GONE);
        if (barBox != null) barBox.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private boolean hasNext() {
        // 刷剧：永远可以往上滑。地址没到就翻到占位页（封面先铺），不再弹回去。
        if (feedMode) return true;
        // 完整剧情：有下一集就允许滑，地址没到也只是先显示「正在接入」占位，
        // 不再「先弹回去等人备好」——那正是连滑几集就卡住的原因。
        if (hongguo && total > 0) return index + 1 < total;
        return hongguo && nextUrl != null;
    }

    private boolean hasPrevReady() {
        if (feedMode) return !feedHist.isEmpty();
        return hongguo && index > 0;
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
    private boolean pageBusy = false;
    private int pageOutY = 0;
    private boolean pageNext = true;

    /* 翻页只用定时器收尾，不挂动画回调：上一次翻页的动画如果再被新手势覆盖，
       withEndAction 会直接丢掉 —— 那就是「连滑 10 下只翻 9 次」的原因。 */
    private final Runnable pageDone = new Runnable() {
        public void run() {
            if (!pageBusy) return;
            pageBusy = false;
            if (pageNext) goNext(); else goPrev();
            if (video != null) {
                video.animate().cancel();
                video.setTranslationY(-pageOutY);
                video.animate().translationY(0).setDuration(160).start();
            }
        }
    };

    private void slidePage(final int outY, final boolean next) {
        if (video == null) { if (next) goNext(); else goPrev(); return; }
        if (pageBusy) {                  // 上一页还没滑完：先把它补完，绝不吞掉这次滑动
            ui.removeCallbacks(pageDone);
            pageDone.run();
        }
        pageBusy = true;
        pageOutY = outY;
        pageNext = next;
        video.animate().cancel();
        video.animate().translationY(outY).setDuration(120).start();
        ui.removeCallbacks(pageDone);
        ui.postDelayed(pageDone, 120);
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
    /** 真画面尺寸和上次排版用的不一致就重排（换剧时容易拿上一部的比例排版）。 */
    private void watchAspect() {
        if (aspectWatch != null) ui.removeCallbacks(aspectWatch);
        final long[] until = new long[]{ System.currentTimeMillis() + 4000 };
        aspectWatch = new Runnable() {
            public void run() {
                boolean live = false;
                if (video != null) {
                    int w = 0, h = 0;
                    try { w = video.getVideoWidth(); h = video.getVideoHeight(); } catch (Throwable ignored) { }
                    if (w > 0 && h > 0) {
                        live = true;
                        if (w != vw || h != vh || w != fitW || h != fitH) {
                            vw = w;
                            vh = h;
                            fit();
                        }
                    }
                }
                if (live && System.currentTimeMillis() < until[0]) ui.postDelayed(this, 260);
            }
        };
        ui.postDelayed(aspectWatch, 120);
    }

    private void fit() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        if (bareFull) {
            // 竖屏全屏：铺满（左右略裁，像短视频那样），不留黑边
            int W = dm.widthPixels, H = dm.heightPixels;
            if (vw > 0 && vh > 0) {
                float s = Math.max((float) W / vw, (float) H / vh);
                lp.width = Math.round(vw * s);
                lp.height = Math.round(vh * s);
            } else {
                lp.width = W;
                lp.height = H;
            }
            lp.gravity = Gravity.CENTER;
            lp.topMargin = 0;
            video.setLayoutParams(lp);
            fitW = vw; fitH = vh;
            placeDanmaku();
            placeCtl();
            return;
        }
        if (portrait) {
            int W = dm.widthPixels, H = dm.heightPixels;
            // 竖屏就是红果那种满屏：画面按中心裁切铺满整块屏，信息叠在画面上，
            // 不再缩成一个小框、上下留一堆黑
            int sw = vw > 0 ? vw : fitW, sh = vh > 0 ? vh : fitH;
            boolean srcPortrait = sw > 0 && sh > 0 && sh >= sw;
            if (sw > 0 && sh > 0) {
                // 竖屏源才铺满（左右略裁）；横屏源必须整幅塞进去，不然只剩中间一条
                float sc = srcPortrait
                        ? Math.max((float) W / sw, (float) H / sh)
                        : Math.min((float) W / sw, (float) H / sh);
                lp.width = Math.round(sw * sc);
                lp.height = Math.round(sh * sc);
            } else {
                lp.width = W;
                lp.height = H;
            }
            if (srcPortrait) {
                lp.gravity = Gravity.CENTER;
                lp.topMargin = 0;
            } else {
                // 横屏源放进竖屏壳子：摆在「顶栏以下、信息块以上」的正中间。
                // 以前是按整屏居中，结果上方空出一大块黑，看着像没加载出来。
                int top = statusBarH() + Ui.dp(this, 52);
                int infoTop = H - Ui.dp(this, 210);
                if (fbBottom != null) {
                    int[] bl = new int[2];
                    fbBottom.getLocationInWindow(bl);
                    if (bl[1] > top) infoTop = bl[1] - Ui.dp(this, 6);
                }
                int avail = Math.max(Ui.dp(this, 120), infoTop - top);
                if (lp.height > avail) {
                    float k = avail / (float) lp.height;
                    lp.width = Math.round(lp.width * k);
                    lp.height = avail;
                }
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.topMargin = top + Math.max(0, (avail - lp.height) / 2);
            }
            video.setLayoutParams(lp);
            fitW = vw; fitH = vh;

            placeDanmaku();
            placeFeedInfo();
            placeCtl();
            placeBottomStack();
            syncFullBtn();
            return;
        }
        if (vw <= 0 || vh <= 0) return;
        float scale = Math.min((float) dm.widthPixels / vw, (float) dm.heightPixels / vh);
        lp.width = Math.round(vw * scale);
        lp.height = Math.round(vh * scale);
        lp.gravity = Gravity.CENTER;
        lp.topMargin = 0;
        video.setLayoutParams(lp);

        fitW = vw; fitH = vh;
        placeDanmaku();
        placeCtl();
    }

    /** 弹幕层跟着画面走：同宽同高、同一个位置。 */
    private void placeDanmaku() {
        if (dmView == null || video == null) return;
        FrameLayout.LayoutParams dlp = (FrameLayout.LayoutParams) dmView.getLayoutParams();
        FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) video.getLayoutParams();
        dlp.width = vlp.width;
        dlp.height = vlp.height;
        dlp.gravity = vlp.gravity;
        dlp.topMargin = vlp.topMargin + Ui.dp(this, 58);
        dlp.leftMargin = vlp.leftMargin;
        dlp.rightMargin = vlp.rightMargin;
        if (dlp.height > 0) dlp.height = Math.max(Ui.dp(this, 120), dlp.height - Ui.dp(this, 58));
        dmView.setLayoutParams(dlp);
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        boolean land = c.orientation == Configuration.ORIENTATION_LANDSCAPE;
        video.postDelayed(this::fit, 120);
        if (fbBottom != null) fbBottom.postDelayed(this::alignRail, 220);
        if (ctl != null) { ctl.hideNow(); ctl.postDelayed(this::placeCtl, 160); }
        // 转屏后 surface 重建，偶尔会停在 alpha=0：声音在放、画面全黑
        ui.postDelayed(this::ensureVideoVisible, 480);
        if (hint != null && hint.getLayoutParams() instanceof FrameLayout.LayoutParams) {
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) hint.getLayoutParams();
            int h = getResources().getDisplayMetrics().heightPixels;
            lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            lp.topMargin = Math.round(h * (land ? 0.16f : 0.26f));
            hint.setLayoutParams(lp);
        }
    }

    /**
     * 从刷剧原地进「完整剧情」：不重开播放器、不经过详情页，
     * 播放不断，只是把这一页从「一屏一部」切成「同一部连着看」。
     */
    /** 从完整剧情退回「刷剧」这一层：同一个播放器、同一部剧，不重开、不跳客厅。 */
    private void backToFeed() {
        if (!epMode) return;
        epMode = false;
        feedMode = true;
        if (fbMenu != null) fbMenu.setText("‹ 客厅");
        if (bottomNav != null) bottomNav.setVisibility(View.VISIBLE);
        if (bottomNavBox != null) bottomNavBox.setVisibility(View.VISIBLE);
        if (fbMine != null) fbMine.setVisibility(View.GONE);
        if (fbDirChip != null) fbDirChip.setText("上滑换剧");
        refreshFeedMeta();
        applyPlayMode();
        notifyFeedShown();
        ui.postDelayed(this::fit, 40);
        ui.postDelayed(new Runnable() {
            public void run() { fit(); placeFeedInfo(); alignRail(); }
        }, 120);
        showHint("已回到推荐");
        hideHintSoon();
    }

    private void enterFullPlay() {
        if (!feedMode) return;
        feedMode = false;
        epMode = true;
        if (fbMenu != null) fbMenu.setText("‹ 推荐");
        // 从刷剧原地切进来时 playFid 可能是空的（冷启动没带 fid），
        // 空 id 会让 sameDrama 放行任何剧的集地址 —— 上滑就串到别的剧去了。
        if (playFid == null || playFid.isEmpty()) playFid = feedId;
        // 进完整剧情：底部三栏收起，顶部「我的」回来
        if (bottomNav != null) bottomNav.setVisibility(View.GONE);
        if (fbBottom != null) fbBottom.setPadding(Ui.dp(this, 16), 0, Ui.dp(this, 16), 0);
        if (fbMine != null) fbMine.setVisibility(View.VISIBLE);
        applyPlayMode();
        // 让网页把这部剧的选集拉下来（不切页面），随取随备第 2 集
        if (!feedId.isEmpty()) {
            RoomWebActivity.js("window.__vodEnterFull&&window.__vodEnterFull('" + feedId + "')");
            lastNextAsk = 0;
            RoomWebActivity.js("window.__vodNeedNext&&window.__vodNeedNext(" + (index + 1) + ")");
        }
        ui.postDelayed(this::fit, 60);
        ui.postDelayed(new Runnable() { public void run() { placeFeedInfo(); alignRail(); } }, 140);
        showHint("完整剧情 · 上滑换集");
        hideHintSoon();
        // 竖屏不弹控制条：底部那条细红条一直显着，进度看得见，
        // 弹出来反而会压在剧名和简介上（这是用户明确要的）。
        if (!portrait && ctl != null) ui.postDelayed(new Runnable() { public void run() { ctl.show(); } }, 260);
    }

    /** 换了一部剧，顶栏（竖屏 tab / 横屏左上角）的剧名同步。 */
    private void syncTitles() {
        String t = pTitle == null ? "" : pTitle.getText().toString();
        if (titleView != null) titleView.setText(t);
        if (fbTabText != null && !feedMode) fbTabText.setText(t);
    }

    /** 刷剧 ↔ 完整剧情 之间切换时，把同一套控件上的文案换过来。 */
    private void applyPlayMode() {
        if (fbTabText != null) {
            fbTabText.setText(feedMode ? "推荐" : (pTitle == null ? "" : pTitle.getText().toString()));
            fbTabText.setTextSize(feedMode ? 16.5f : 15f);
        }
        if (fbTabBox != null && fbTabBox.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            // 「推荐」留 56dp 刚好；剧名要自己撑开，不然显示成「万妖…」
            LinearLayout.LayoutParams tlp = (LinearLayout.LayoutParams) fbTabBox.getLayoutParams();
            tlp.width = feedMode ? Ui.dp(this, 56) : ViewGroup.LayoutParams.WRAP_CONTENT;
            fbTabBox.setLayoutParams(tlp);
        }
        if (fbDirChip != null) fbDirChip.setText(feedMode ? "上滑换剧" : "上滑换集");
        if (fbNextIcon != null) fbNextIcon.setText(feedMode ? "✕" : "»");
        if (fbNextLabel != null) fbNextLabel.setText(feedMode ? "不感兴趣" : "下一集");
        refreshFeedMeta();
    }

    /** 原生播放器是否还活着（网页/启动逻辑用来判断要不要重新起播） */
    public static boolean alive() {
        return CUR != null && CUR.get() != null;
    }

    /** 打开这部剧的选集页（不自动起播），当前播放器退场。 */
    @Override
    public void finish() {
        // 退出播放器：这一集下完的直接删，别把缓存留给下一次
        try { if (appliedUri != null) HgApi.dropWhenDone(appliedUri.toString()); } catch (Throwable ignored) { }
        // 先告诉网页「回到你原来那一层」，再关自己：这样从详情/搜索/收藏点进来的，
        // 退出后还是那一页（滚动位置也还原），不会莫名其妙落到客厅。
        try { RoomWebActivity.js("window.__vodReturn&&window.__vodReturn('" + origin + "')"); } catch (Throwable ignored) { }
        super.finish();
        // 关掉也要硬切：返回时若还滑一下，和进来的硬切不对称，看着更乱
        overridePendingTransition(0, 0);
    }

    /** 刷剧里把本剧后面几集也排上（原生只能喊网页，具体排队在网页那层做）。 */
    private void warmFeedEpAhead(int n) {
        try { RoomWebActivity.js("window.__vodPrefetch&&window.__vodPrefetch(" + n + ")"); } catch (Throwable ignored) { }
    }

    private void openList() {
        if (feedId != null && !feedId.isEmpty()) {
            RoomWebActivity.js("window.__vodOpenList&&window.__vodOpenList('" + feedId + "')");
        }
        finish();
    }

    /* ───────── 自制细控制条（替掉又大又粗的系统 MediaController） ───────── */

    /** 贴着画面底部的窄条：播放键 + 一条 2.5dp 细轨 + 小圆点 + 小号时间。 */
    private void buildCtl(FrameLayout root) {
        ctl = new Ctl(this);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 36));
        lp.gravity = Gravity.TOP;
        lp.leftMargin = Ui.dp(this, 12);
        lp.rightMargin = Ui.dp(this, 12);
        lp.topMargin = Ui.dp(this, 600);   // 先随便放，等 fit() 按画面位置校正
        root.addView(ctl, lp);
    }

    /** 控制条跟着画面走：竖屏贴在画面下沿内侧，横屏贴在屏幕底部。 */
    private void placeCtl() {
        if (ctl == null || video == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) ctl.getLayoutParams();
        FrameLayout.LayoutParams vlp = (FrameLayout.LayoutParams) video.getLayoutParams();
        int[] scr = screenPx();
        if (portrait && fbFoot != null) {
            // 控制条挪到最下面（入口条上方）：中间那条高度正好是烧录字幕的位置，
            // 摆那儿会把字幕盖掉。底部这块本来就没有字幕。
            int navH = bottomNavBox != null && bottomNavBox.getVisibility() == View.VISIBLE
                    ? bottomNavBox.getHeight() : 0;
            int footH = fbFoot != null && fbFoot.getVisibility() == View.VISIBLE ? fbFoot.getHeight() : 0;
            // 信息块（剧名/集数/简介/展开）是独立一层，压在入口条上面。
            // 进度条必须再往上一层，否则会横穿简介文字（之前就是这个位置串了）。
            // 信息块离底的距离是固定的（刷剧 112dp / 完整剧情 64dp），
            // 直接拿它加信息块自身高度算，不依赖 getTop() 的布局时序。
            int infoGap = Ui.dp(this, feedMode ? 112 : 64);
            int infoH = fbBottom != null && fbBottom.getVisibility() == View.VISIBLE ? fbBottom.getHeight() : 0;
            int bottomMargin = Math.max(navH + footH + Ui.dp(this, 6), infoGap + infoH + Ui.dp(this, 8));
            lp.gravity = Gravity.BOTTOM;
            lp.topMargin = 0;
            lp.bottomMargin = bottomMargin;
            lp.leftMargin = Ui.dp(this, 12);
            lp.rightMargin = Ui.dp(this, 12);
            ctl.setLayoutParams(lp);
            return;
        }
        if (bareFull) {
            lp.gravity = Gravity.BOTTOM;
            lp.topMargin = 0;
            lp.bottomMargin = Ui.dp(this, 14);
            lp.leftMargin = Ui.dp(this, 14);
            lp.rightMargin = Ui.dp(this, 14);
            ctl.setLayoutParams(lp);
            return;
        }
        if (portrait) {
            lp.gravity = Gravity.TOP;
            int bottom = vlp.topMargin + vlp.height;
            lp.topMargin = Math.max(Ui.dp(this, 60) + statusBarH(), bottom - Ui.dp(this, 52));
        } else {
            lp.gravity = Gravity.BOTTOM;
            lp.topMargin = 0;
            // 贴底，只留一点呼吸位（抬太高像悬在半空，很不像播放器）
            lp.bottomMargin = Ui.dp(this, 12);
            lp.leftMargin = Ui.dp(this, 16);
            lp.rightMargin = Ui.dp(this, 16);
        }
        ctl.setLayoutParams(lp);
    }

    private class Ctl extends FrameLayout {
        boolean shown = false;
        final SeekRow row;
        final TextView play, time, dm;
        final Runnable autoHide = new Runnable() {
            public void run() { if (!row.dragging) hide(); }
        };

        Ctl(android.content.Context c) {
            super(c);
            GradientDrawable bg = new GradientDrawable();
            // 更通透的底：横屏全屏贴在画面最底部，会盖到烧录字幕，
            // 半透明之后字还能透出来（以前 0x7A 太实，糊成一片）
            bg.setColor(0x66000000);
            bg.setCornerRadius(Ui.dp(VideoActivity.this, 14));
            bg.setStroke(Ui.dp(VideoActivity.this, 1), 0x1CFFFFFF);
            setBackground(bg);
            setPadding(Ui.dp(VideoActivity.this, 12), 0, Ui.dp(VideoActivity.this, 12), 0);
            setVisibility(View.GONE);
            setAlpha(0f);

            LinearLayout rowBox = new LinearLayout(c);
            rowBox.setOrientation(LinearLayout.HORIZONTAL);
            rowBox.setGravity(Gravity.CENTER_VERTICAL);
            addView(rowBox, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            play = new TextView(c);
            play.setText("▶");
            play.setTextSize(12f);
            play.setTextColor(0xFFF6F1E7);
            play.setGravity(Gravity.CENTER);
            play.setOnClickListener(v -> {
                try {
                    if (video.isPlaying()) { video.pause(); play.setText("▶"); }
                    else { video.start(); play.setText("❚❚"); }
                } catch (Throwable ignored) { }
                bump();
            });
            rowBox.addView(play, new LinearLayout.LayoutParams(
                    Ui.dp(VideoActivity.this, 22), Ui.dp(VideoActivity.this, 32)));

            row = new SeekRow(c);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0,
                    Ui.dp(VideoActivity.this, 32), 1f);
            rlp.leftMargin = Ui.dp(VideoActivity.this, 4);
            rlp.rightMargin = Ui.dp(VideoActivity.this, 8);
            rowBox.addView(row, rlp);

            time = new TextView(c);
            time.setText("00:00 / 00:00");
            time.setTextSize(10f);
            time.setTextColor(0xCCFFFFFF);
            time.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
            rowBox.addView(time, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(VideoActivity.this, 32)));

            // 弹幕开关就放在进度条这一行，控制条淡入淡出时它跟着一起走
            dm = new TextView(c);
            dm.setTextSize(9.5f);
            dm.setGravity(Gravity.CENTER);
            dm.setPadding(Ui.dp(VideoActivity.this, 7), 0, Ui.dp(VideoActivity.this, 7), 0);
            dm.setTextColor(dmOn ? 0xFFFFD8C7 : 0x99FFFFFF);
            GradientDrawable dbg = new GradientDrawable();
            dbg.setColor(0x33FFFFFF);
            dbg.setCornerRadius(Ui.dp(VideoActivity.this, 10));
            dm.setBackground(dbg);
            dm.setText(dmOn ? "弹幕 开" : "弹幕 关");
            dm.setOnClickListener(v -> { toggleDanmaku(); bump(); });
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(VideoActivity.this, 26));
            dlp.leftMargin = Ui.dp(VideoActivity.this, 7);
            rowBox.addView(dm, dlp);
            dmCtlBtn = dm;
            syncDmButtons();
        }

        void show() {
            // 竖屏壳子只用底部那条常显细条，不弹这一整条（会压住剧名/简介）
            if (portrait && !bareFull) { return; }
            shown = true;
            removeCallbacks(autoHide);
            setVisibility(View.VISIBLE);
            animate().alpha(1f).setDuration(140).start();
            sync();
            postDelayed(autoHide, 3200);
        }

        void hide() {
            shown = false;
            removeCallbacks(autoHide);
            animate().alpha(0f).setDuration(160).withEndAction(new Runnable() {
                public void run() { if (!shown) setVisibility(View.GONE); }
            }).start();
        }

        void hideNow() {
            shown = false;
            removeCallbacks(autoHide);
            animate().cancel();
            setAlpha(0f);
            setVisibility(View.GONE);
        }

        /** 拖进度、点按钮都算「还在用」，别急着收。 */
        void bump() {
            removeCallbacks(autoHide);
            if (shown) postDelayed(autoHide, 3200);
        }

        /** 拖动过程中只刷新时间，别去动进度（进度是手指说了算）。 */
        void syncTimeOnly() {
            if (video == null) return;
            int d = 0;
            try { d = video.getDuration(); } catch (Throwable ignored) { }
            if (d > 0) time.setText(fmtClock((long) (row.p * d)) + " / " + fmtClock(d));
        }

        void sync() {
            if (video == null) return;
            int d = 0, p = 0;
            try { d = video.getDuration(); p = video.getCurrentPosition(); } catch (Throwable ignored) { }
            if (d <= 0) d = 0;
            if (!row.dragging) row.setP(d > 0 ? (float) p / d : 0f);
            time.setText(fmtClock(row.dragging ? (long) (row.p * d) : p) + " / " + fmtClock(d));
            play.setText(video.isPlaying() ? "❚❚" : "▶");
        }
    }

    /** 一条细轨 + 小圆点，按住就能拖，比系统那条粗 seekbar 细一半。 */
    private class SeekRow extends View {
        float p = 0f;
        boolean dragging = false;
        final android.graphics.Paint pt = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);

        SeekRow(android.content.Context c) { super(c); }

        void setP(float v) {
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            if (Math.abs(v - p) < 0.001f) return;
            p = v;
            invalidate();
        }

        private float at(float x) {
            int w = getWidth() - Ui.dp(VideoActivity.this, 12);
            float left = Ui.dp(VideoActivity.this, 6);
            float v = (x - left) / Math.max(1, w);
            if (v < 0f) v = 0f;
            if (v > 1f) v = 1f;
            return v;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    p = at(e.getX());
                    invalidate();
                    if (ctl != null) ctl.syncTimeOnly();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    try {
                        int d = video.getDuration();
                        if (d > 0) video.seekTo((int) (p * d));
                    } catch (Throwable ignored) { }
                    if (ctl != null) ctl.bump();
                    invalidate();
                    return true;
            }
            return super.onTouchEvent(e);
        }

        @Override
        protected void onDraw(android.graphics.Canvas cv) {
            int w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float left = Ui.dp(VideoActivity.this, 6);
            float right = w - Ui.dp(VideoActivity.this, 6);
            float cy = h / 2f;
            float th = Ui.dp(VideoActivity.this, 2.5f);
            float r = th / 2f;

            pt.setStyle(android.graphics.Paint.Style.FILL);
            pt.setColor(0x33FFFFFF);
            cv.drawRoundRect(left, cy - r, right, cy + r, r, r, pt);

            float x = left + (right - left) * p;
            if (p > 0.002f) {
                pt.setColor(0xFFFF7A45);
                cv.drawRoundRect(left, cy - r, x, cy + r, r, r, pt);
            }
            pt.setColor(0xFFFFFFFF);
            cv.drawCircle(x, cy, Ui.dp(VideoActivity.this, 4.5f), pt);
            pt.setColor(0x66FF7A45);
            cv.drawCircle(x, cy, Ui.dp(VideoActivity.this, 7f), pt);
        }
    }

    /** 秒数 → 00:00 / 01:02:03（长片也不撑破时间那一格）。 */
    private String fmtClock(long ms) {
        if (ms < 0) ms = 0;
        long all = ms / 1000;
        long h = all / 3600, m = (all % 3600) / 60, sec = all % 60;
        if (h > 0) return String.format("%d:%02d:%02d", h, m, sec);
        return String.format("%02d:%02d", m, sec);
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

    /** 右上角小号时间 + 网络：系统状态栏被播放器藏了，用它补一眼能看到的标识。 */
    private void buildStatusMini(FrameLayout root) {
        TextView t = new TextView(this);
        t.setTextSize(8.5f);
        t.setTextColor(0xCCFFFFFF);
        t.setSingleLine(true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(Ui.dp(this, 6), Ui.dp(this, 1), Ui.dp(this, 6), Ui.dp(this, 1));
        t.setShadowLayer(4, 0, 1, 0xCC000000);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0x33000000);
        bg.setCornerRadius(Ui.dp(this, 8));
        t.setBackground(bg);
        t.setClickable(false);
        t.setFocusable(false);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.END;
        lp.topMargin = Ui.dp(this, 4);
        lp.rightMargin = Ui.dp(this, 10);
        root.addView(t, lp);
        statusMini = t;
        refreshStatusMini();
    }

    private String netLabel() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return "网络";
            Network n = cm.getActiveNetwork();
            if (n == null) return "离线";
            NetworkCapabilities c = cm.getNetworkCapabilities(n);
            if (c == null) return "网络";
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return "WiFi";
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return "有线";
            if (c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) {
                try {
                    TelephonyManager tm = (TelephonyManager) getSystemService(Context.TELEPHONY_SERVICE);
                    int type = tm == null ? 0 : tm.getDataNetworkType();
                    if (Build.VERSION.SDK_INT >= 29 && type == TelephonyManager.NETWORK_TYPE_NR) return "5G";
                    if (type == TelephonyManager.NETWORK_TYPE_LTE) return "4G";
                    if (type == TelephonyManager.NETWORK_TYPE_UMTS
                            || type == TelephonyManager.NETWORK_TYPE_HSDPA
                            || type == TelephonyManager.NETWORK_TYPE_HSUPA
                            || type == TelephonyManager.NETWORK_TYPE_HSPA
                            || type == TelephonyManager.NETWORK_TYPE_HSPAP) return "3G";
                } catch (Throwable ignored) { }
                return "移动";
            }
            return "网络";
        } catch (Throwable ignored) {
            return "网络";
        }
    }

    private void refreshStatusMini() {
        if (statusMini == null) return;
        String time = new SimpleDateFormat("HH:mm", Locale.CHINA).format(new Date());
        statusMini.setText(time + " " + netLabel());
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
        // 一层一层退：搜索浮层 → 弹层 → 全屏 → 横屏 → 完整剧情 → 刷剧 → 关闭
        if (qsMask != null && qsMask.getVisibility() == View.VISIBLE) { closeQuickSearch(); return; }
        if (cmPanel != null) { closeComments(); return; }
        if (seriesSheet != null) { closeSeriesSheet(); return; }
        if (bareFull) { exitFullBare(); return; }
        if (!portrait) { toPortrait(); return; }
        // 完整剧情是从刷剧页点进来的：返回先回刷剧这一层，而不是直接把播放器关了
        if (epMode) { backToFeed(); return; }
        finish();
    }

    /** 从横屏退回竖屏壳子（刷剧的话把竖屏那套 UI 原样摆回来，画面继续播不重开）。 */
    private void toPortrait() {
        portrait = true;
        rotated = true;
        if (rateV != null) rateV.setVisibility(View.GONE);
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        if (fbTop != null) fbTop.setVisibility(View.VISIBLE);
        if (fbRail != null) fbRail.setVisibility(View.VISIBLE);
        if (fbBottom != null) fbBottom.setVisibility(View.VISIBLE);
        if (fbFoot != null) fbFoot.setVisibility(View.VISIBLE);
        if (fbScrim != null) fbScrim.setVisibility(View.VISIBLE);
        if (bottomNavBox != null) bottomNavBox.setVisibility(feedMode ? View.VISIBLE : View.GONE);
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
        ui.postDelayed(this::ensureVideoVisible, 420);
    }

    @Override
    protected void onPause() {
        // 搜红果里选了一部：新播放器已经盖上来，这个就别留在返回栈里了
        if (qsPickPending) {
            qsPickPending = false;
            finish();
        }
        // 看片中途切去别的 App（比如进游戏），把桌宠放出来
        if (hongguo) PetService.setHidden(false);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        ticker.removeCallbacksAndMessages(null);
        // 退出播放器：缓存收敛到最近 3 集（看一集删一集），顺手清 .enc 残片
        try { HgApi.trimNow(); } catch (Throwable ignored) { }
        if (seriesSheet != null) {
            try { if (seriesSheet.getParent() instanceof ViewGroup)
                ((ViewGroup) seriesSheet.getParent()).removeView(seriesSheet); } catch (Throwable ignored) { }
            seriesSheet = null;
            seriesSheetPanel = null;
            seriesSheetBody = null;
        }
        boolean wasCurrent = (CUR == null || CUR.get() == this);
        if (CUR != null && CUR.get() == this) CUR = null;
        // 搜索播放器退出：把网页的搜索锁放掉，推荐页暖机恢复；
        // 旧播放器被新播放器顶掉时 CUR 已指向新的，不能误释放。
        if ("search".equals(origin) && wasCurrent) {
            try { RoomWebActivity.js("window.__vodSearchRelease&&window.__vodSearchRelease()"); } catch (Throwable ignored) { }
        }
        try { if (video != null) { video.stopPlayback(); video.releasePlayer(); } } catch (Throwable ignored) { }
        if (hongguo) PetService.setHidden(false);
        super.onDestroy();
    }
}
