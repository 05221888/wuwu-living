package com.wuwu.dafeizhu;

import android.content.Context;
import android.graphics.Matrix;
import android.net.Uri;
import android.view.Gravity;
import android.view.TextureView;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.VideoSize;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;

/**
 * 自带内核的播放器控件（对外尽量长得像 VideoView，替换成本最低）。
 *
 * 为什么不用系统 VideoView / MediaPlayer：
 *   红果现在给的是 H.265(HEVC) 片源，小米 Android 10 那套
 *   media.extractor / libmmparser_lite 解析这类 mp4 会直接 SIGSEGV，
 *   解析器进程一死，MediaPlayer 既不 prepared 也不回调 error —— 就是白屏。
 *   ExoPlayer 用自己实现的 Mp4Extractor 解析容器，再用 MediaCodec 硬解，
 *   整条路不碰系统那个会崩的解析器。
 *
 * 为什么里面是 TextureView：
 *   SurfaceView 的 Surface 交给 ExoPlayer 时首帧会落到一个哑表面上（日志里
 *   renderedFirstFrame 的 Surface(name=null)），画面永远不出来。TextureView
 *   用自家纹理当画布，稳定出画。
 *
 * 注意 TextureView 不会自己保持画面比例（默认是把内容拉伸铺满控件），
 * 所以这里必须自己用 Matrix 做「等比缩放 + 居中」，否则 16:9 的片子塞进
 * 竖屏的盒子里就会整个拉长（4.64 就是踩了这个坑）。
 */
public class HgPlayerView extends FrameLayout {

    public interface PreparedListener { void onPrepared(HgPlayerView v); }
    public interface ErrorListener { boolean onError(HgPlayerView v, int what, int extra); }
    public interface CompleteListener { void onCompletion(HgPlayerView v); }

    private final TextureView tex;
    private ExoPlayer player;
    private PreparedListener prepared;
    private ErrorListener error;
    private CompleteListener complete;

    /** 画面按旋转角修正后的显示尺寸，给 VideoActivity 算布局用 */
    private int vidW, vidH;
    /** 解码器给出来的原始尺寸与像素宽高比 */
    private int rawW, rawH;
    private float par = 1f;
    private int rot = 0;

    private boolean looping;
    private boolean notified;
    private float speed = 1f;
    private Uri curUri;

    public HgPlayerView(Context c) {
        super(c);
        tex = new TextureView(c);
        tex.setOpaque(true);
        addView(tex, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER));
        build();
    }

    private void build() {
        try {
            DefaultRenderersFactory rf = new DefaultRenderersFactory(getContext());
            rf.setEnableDecoderFallback(true);
            // ★ 红果片源被标成 HEVC level 6.2（hvc1.1.6.L186），ExoPlayer 会因此
            //   判定「超出解码器能力」而把整条视频轨排除掉 —— 结果是只有声音没有画面。
            //   实际分辨率只有 360p~1080p，level 只是元数据，强制选中它。
            androidx.media3.exoplayer.trackselection.DefaultTrackSelector ts =
                    new androidx.media3.exoplayer.trackselection.DefaultTrackSelector(getContext());
            ts.setParameters(ts.buildUponParameters()
                    .setExceedRendererCapabilitiesIfNecessary(true)
                    .build());
            // 起播别等 2.5 秒的「安全缓冲」：本机流就在 WiFi/本机端口上，
            // 300ms 就能出第一帧；卡了再回缓冲，比黑屏干等强。
            androidx.media3.exoplayer.DefaultLoadControl lc =
                    new androidx.media3.exoplayer.DefaultLoadControl.Builder()
                            .setBufferDurationsMs(4000, 30000, 300, 900)
                            .setPrioritizeTimeOverSizeThresholds(true)
                            .build();
            androidx.media3.datasource.DefaultHttpDataSource.Factory http =
                    new androidx.media3.datasource.DefaultHttpDataSource.Factory()
                            .setConnectTimeoutMs(6000)
                            .setReadTimeoutMs(20000)
                            .setAllowCrossProtocolRedirects(true);
            androidx.media3.datasource.DefaultDataSource.Factory dsf =
                    new androidx.media3.datasource.DefaultDataSource.Factory(getContext(), http);
            androidx.media3.exoplayer.source.DefaultMediaSourceFactory msf =
                    new androidx.media3.exoplayer.source.DefaultMediaSourceFactory(dsf);
            player = new ExoPlayer.Builder(getContext(), rf)
                    .setTrackSelector(ts)
                    .setLoadControl(lc)
                    .setMediaSourceFactory(msf)
                    .build();
            player.setVideoTextureView(tex);
            player.addListener(new Player.Listener() {
                @Override
                public void onPlaybackStateChanged(int state) {
                    if (state == Player.STATE_READY) {
                        if (speed != 1f) applySpeed();
                        applyFit();
                        if (!notified) {
                            notified = true;
                            if (prepared != null) prepared.onPrepared(HgPlayerView.this);
                        }
                    } else if (state == Player.STATE_ENDED) {
                        if (looping && player != null) {
                            player.seekTo(0);
                            player.setPlayWhenReady(true);
                            return;
                        }
                        if (complete != null) complete.onCompletion(HgPlayerView.this);
                    }
                }

                @Override
                public void onVideoSizeChanged(VideoSize size) {
                    if (size == null || size.width <= 0 || size.height <= 0) return;
                    rawW = size.width;
                    rawH = size.height;
                    par = size.pixelWidthHeightRatio > 0 ? size.pixelWidthHeightRatio : 1f;
                    rot = size.unappliedRotationDegrees;
                    boolean swap = (rot == 90 || rot == 270);
                    vidW = Math.round((swap ? rawH : rawW) * par);
                    vidH = swap ? rawW : rawH;
                    android.util.Log.i("DFZPLAY", "videoSize raw=" + rawW + "x" + rawH
                            + " par=" + par + " rot=" + rot + " -> " + vidW + "x" + vidH);
                    applyFit();
                }

                @Override
                public void onPlayerError(PlaybackException e) {
                    android.util.Log.e("DFZPLAY", "exo error " + e.getErrorCodeName() + " " + e.getMessage());
                    if (error != null) error.onError(HgPlayerView.this, 1, 1);
                }
            });
        } catch (Throwable t) {
            android.util.Log.e("DFZPLAY", "exo build fail " + t);
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        applyFit();
    }

    /**
     * 把画面等比缩放到控件里并居中（多余的地方留黑），必要时先按 rot 转正。
     * TextureView.setTransform 的矩阵是「在控件坐标系里作用在默认铺满效果上」的，
     * 所以先算出默认拉伸系数 kx/ky，再把缩放比改成同一个 s。
     */
    private void applyFit() {
        if (rawW <= 0 || rawH <= 0) return;
        int W = getWidth(), H = getHeight();
        if (W <= 0 || H <= 0) return;
        float tw = rawW * par, th = rawH;
        float kx = W / tw, ky = H / th;
        Matrix m = new Matrix();
        if (rot == 0 || rot == 180) {
            float s = Math.min(kx, ky);
            m.setScale(s / kx, s / ky);
            m.postTranslate((W - tw * s) / 2f, (H - th * s) / 2f);
            if (rot == 180) m.postRotate(180, W / 2f, H / 2f);
        } else {
            // 90/270：先把非等比拉伸抵消回像素空间，再旋转、等比缩放、居中
            float s = Math.min(W / th, H / tw);
            m.setScale(1f / kx, 1f / ky);
            m.postRotate(rot);
            m.postScale(s, s);
            if (rot == 90) m.postTranslate(W / 2f + th * s / 2f, (H - tw * s) / 2f);
            else m.postTranslate(W / 2f - th * s / 2f, (H - tw * s) / 2f);
        }
        tex.setTransform(m);
    }

    /* ── 对外 API：对齐 VideoView 用得上的那一小撮 ── */

    public void setVideoURI(Uri u) {
        curUri = u;
        notified = false;
        vidW = 0; vidH = 0;
        rawW = 0; rawH = 0;
        rot = 0; par = 1f;
        if (player == null) build();
        try {
            player.setMediaItem(MediaItem.fromUri(u));
            player.prepare();
        } catch (Throwable t) {
            android.util.Log.e("DFZPLAY", "setMediaItem fail " + t);
            if (error != null) error.onError(this, 1, 1);
        }
    }

    public Uri getUri() { return curUri; }

    public void start() {
        if (player == null) return;
        try {
            if (player.getPlaybackState() == Player.STATE_IDLE) player.prepare();
            player.setPlayWhenReady(true);
        } catch (Throwable ignored) { }
    }

    public void pause() {
        if (player == null) return;
        try { player.setPlayWhenReady(false); } catch (Throwable ignored) { }
    }

    public void stopPlayback() {
        if (player == null) return;
        try { player.stop(); } catch (Throwable ignored) { }
        notified = false;
    }

    public void releasePlayer() {
        try { if (player != null) { player.release(); player = null; } } catch (Throwable ignored) { }
    }

    public void seekTo(int ms) {
        if (player == null) return;
        try { player.seekTo(Math.max(0, ms)); } catch (Throwable ignored) { }
    }

    public int getCurrentPosition() {
        if (player == null) return 0;
        try { return (int) Math.max(0, player.getCurrentPosition()); } catch (Throwable t) { return 0; }
    }

    public int getDuration() {
        if (player == null) return -1;
        try {
            long d = player.getDuration();
            return d > 0 && d != androidx.media3.common.C.TIME_UNSET ? (int) d : -1;
        } catch (Throwable t) { return -1; }
    }

    public boolean isPlaying() {
        if (player == null) return false;
        try { return player.isPlaying(); } catch (Throwable t) { return false; }
    }

    /** 显示尺寸（已按旋转角修正），VideoActivity 用它算布局 */
    public int getVideoWidth() { return vidW; }

    public int getVideoHeight() { return vidH; }

    public void setLooping(boolean b) { looping = b; }

    public void setVideoScalingMode(int mode) { /* 缩放由 applyFit() 自己做 */ }

    public void setSpeed(float r) {
        speed = r <= 0 ? 1f : r;
        applySpeed();
    }

    private void applySpeed() {
        if (player == null) return;
        try {
            boolean was = player.getPlayWhenReady();
            player.setPlaybackParameters(new androidx.media3.common.PlaybackParameters(speed));
            player.setPlayWhenReady(was);
        } catch (Throwable ignored) { }
    }

    public void setOnPreparedListener(PreparedListener l) { prepared = l; }

    public void setOnErrorListener(ErrorListener l) { error = l; }

    public void setOnCompletionListener(CompleteListener l) { complete = l; }
}
