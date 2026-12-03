package com.wuwu.dafeizhu;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.MediaController;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.VideoView;

import java.io.File;

public class VideoActivity extends Activity {

    private VideoView video;
    private TextView tip;
    private int vw, vh;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hideBars();

        String path = getIntent().getStringExtra("path");
        String uriStr = getIntent().getStringExtra("uri");
        String remote = getIntent().getStringExtra("url");
        String title = getIntent().getStringExtra("title");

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

        TextView name = new TextView(this);
        name.setText(title == null ? "" : title);
        name.setTextColor(0xFFEFE9DF);
        name.setTextSize(13);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setShadowLayer(8, 0, 1, 0xCC000000);
        FrameLayout.LayoutParams nLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        nLp.gravity = Gravity.TOP;
        nLp.topMargin = Ui.dp(this, 18);
        nLp.leftMargin = Ui.dp(this, 18);
        nLp.rightMargin = Ui.dp(this, 18);
        root.addView(name, nLp);

        // 横过来看：点右上角切换
        final TextView rotate = new TextView(this);
        rotate.setText("横屏");
        rotate.setTextColor(0xCCEFE9DF);
        rotate.setTextSize(12);
        rotate.setPadding(Ui.dp(this, 12), Ui.dp(this, 7), Ui.dp(this, 12), Ui.dp(this, 7));
        rotate.setBackground(Ui.pill(this, 0x66000000, 0x33FFFFFF));
        rotate.setOnClickListener(v -> {
            boolean land = getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE;
            setRequestedOrientation(land
                    ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
        });
        FrameLayout.LayoutParams rLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rLp.gravity = Gravity.TOP | Gravity.END;
        rLp.topMargin = Ui.dp(this, 14);
        rLp.rightMargin = Ui.dp(this, 14);
        root.addView(rotate, rLp);

        setContentView(root);

        MediaController controller = new MediaController(this);
        controller.setAnchorView(video);
        video.setMediaController(controller);

        video.setOnPreparedListener(mp -> {
            mp.setLooping(false);
            vw = mp.getVideoWidth();
            vh = mp.getVideoHeight();
            try { mp.setVideoScalingMode(android.media.MediaPlayer.VIDEO_SCALING_MODE_SCALE_TO_FIT); } catch (Exception ignored) {}
            video.start();
        });
        video.setOnCompletionListener(mp -> {
            Toast.makeText(this, "放完了", Toast.LENGTH_SHORT).show();
            finish();
        });
        video.setOnErrorListener((mp, what, extra) -> {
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
            video.setVideoURI(u);
            video.requestFocus();
        } catch (Exception e) {
            tip.setText("打不开这个视频");
            tip.setVisibility(View.VISIBLE);
        }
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

    private void fit() {
        if (vw <= 0 || vh <= 0) return;
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float scale = Math.min((float) dm.widthPixels / vw, (float) dm.heightPixels / vh);
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) video.getLayoutParams();
        lp.width = Math.round(vw * scale);
        lp.height = Math.round(vh * scale);
        video.setLayoutParams(lp);
    }

    @Override
    public void onConfigurationChanged(android.content.res.Configuration c) {
        super.onConfigurationChanged(c);
        video.postDelayed(this::fit, 120);
    }

    private void hideBars() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_FULLSCREEN);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) hideBars();
    }
}
