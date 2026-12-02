package com.wuwu.dafeizhu;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.NetworkInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.PermissionRequest;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/**
 * 大肥猪 · Android 外壳
 * 一个全屏 WebView，连本机（同一 Wi-Fi 的电脑）上的大肥猪服务。
 * 首次启动填服务器地址；之后点右下角齿轮可改。
 */
public class MainActivity extends Activity {

    private static final String DEFAULT_URL = "http://10.18.246.60:8890/";
    private static final String ALT_URL = "http://wuwudeMacBook-Pro.local:8890/";
    private static final String PREFS = "dafeizhu";
    private static final String KEY_URL = "server_url";

    private static final int BG = 0xFF0B0C0E;
    private static final int PANEL = 0xFF141518;
    private static final int BRASS = 0xFFC9A26B;
    private static final int IVORY = 0xFFEFE9DF;
    private static final int MUTED = 0xFF8C8B84;
    private static final int DIM = 0xFF6E6C65;

    private static final int REQ_FILE = 1001;
    private static final int REQ_WRITE = 1002;

    private SharedPreferences prefs;
    private String serverHost = "";
    private String currentUrl = "";

    private FrameLayout rootView;
    private WebView web;
    private ProgressBar progress;
    private View loadingOverlay;
    private TextView gear;
    private WebChromeClient chrome;

    private View customView;
    private FrameLayout customContainer;
    private WebChromeClient.CustomViewCallback customCallback;
    private ValueCallback<Uri[]> fileCallback;

    private final Runnable hideLoading = () -> {
        if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);

        String saved = prefs.getString(KEY_URL, "");
        if (saved == null || saved.isEmpty()) {
            showSetup();
        } else {
            loadSite(saved);
        }
    }

    // ───────────────────────── 首次设置 ─────────────────────────

    private void showSetup() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(26), dp(40), dp(26), dp(40));
        scroll.addView(col, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView pig = new ImageView(this);
        int pigId = getResources().getIdentifier("loading_pig", "drawable", getPackageName());
        if (pigId != 0) pig.setImageResource(pigId);
        LinearLayout.LayoutParams pigLp = new LinearLayout.LayoutParams(dp(112), dp(112));
        col.addView(pig, pigLp);

        TextView title = new TextView(this);
        title.setText("大肥猪");
        title.setTextColor(IVORY);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setLetterSpacing(0.08f);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tLp.topMargin = dp(16);
        col.addView(title, tLp);

        TextView slogan = new TextView(this);
        slogan.setText("十间房，一套服务");
        slogan.setTextColor(BRASS);
        slogan.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        slogan.setLetterSpacing(0.18f);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.topMargin = dp(8);
        col.addView(slogan, sLp);

        TextView label = new TextView(this);
        label.setText("电脑上的服务地址");
        label.setTextColor(MUTED);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lLp.topMargin = dp(34);
        col.addView(label, lLp);

        final EditText input = new EditText(this);
        input.setText(prefs.getString(KEY_URL, DEFAULT_URL));
        input.setHint("http://192.168.x.x:8890/");
        input.setHintTextColor(DIM);
        input.setTextColor(IVORY);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setImeOptions(EditorInfo.IME_ACTION_GO);
        input.setBackground(roundRect(PANEL, 0x66C9A26B, 12));
        input.setPadding(dp(14), dp(13), dp(14), dp(13));
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.topMargin = dp(8);
        col.addView(input, iLp);

        TextView hint = new TextView(this);
        hint.setText("手机和电脑连同一个 Wi-Fi，电脑上的大肥猪保持运行。\n地址可在进入后点右下角的设置按钮修改。");
        hint.setTextColor(DIM);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        hint.setLineSpacing(dp(3), 1f);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hLp.topMargin = dp(10);
        col.addView(hint, hLp);

        Button enter = new Button(this);
        enter.setText("进入大肥猪");
        enter.setAllCaps(false);
        enter.setTextColor(BG);
        enter.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        enter.setTypeface(Typeface.DEFAULT_BOLD);
        enter.setBackground(roundRect(BRASS, 0, 12));
        LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        eLp.topMargin = dp(22);
        col.addView(enter, eLp);
        enter.setOnClickListener(v -> submitUrl(input.getText().toString()));

        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                submitUrl(input.getText().toString());
                return true;
            }
            return false;
        });

        TextView alt = new TextView(this);
        alt.setText("连不上？点这里改用电脑名");
        alt.setTextColor(BRASS);
        alt.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        alt.setPadding(dp(8), dp(12), dp(8), dp(12));
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.topMargin = dp(6);
        col.addView(alt, aLp);
        alt.setOnClickListener(v -> {
            input.setText(ALT_URL);
            input.setSelection(input.getText().length());
        });

        root.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setContentView(root);
    }

    private void submitUrl(String raw) {
        String url = normalize(raw);
        if (url == null) {
            toast("地址不对，检查一下再试");
            return;
        }
        prefs.edit().putString(KEY_URL, url).apply();
        loadSite(url);
    }

    // ───────────────────────── 网页容器 ─────────────────────────

    private void loadSite(String url) {
        url = normalize(url);
        if (url == null) {
            showSetup();
            return;
        }
        currentUrl = url;
        serverHost = Uri.parse(url).getHost();

        rootView = new FrameLayout(this);
        rootView.setBackgroundColor(BG);

        web = new WebView(this);
        web.setBackgroundColor(BG);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        configure(web);
        rootView.addView(web, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgressTintList(ColorStateList.valueOf(BRASS));
        progress.setBackgroundColor(Color.TRANSPARENT);
        FrameLayout.LayoutParams pLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(2));
        pLp.gravity = Gravity.TOP;
        rootView.addView(progress, pLp);

        loadingOverlay = buildLoading();
        rootView.addView(loadingOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        gear = buildGear();
        FrameLayout.LayoutParams gLp = new FrameLayout.LayoutParams(dp(36), dp(36));
        gLp.gravity = Gravity.BOTTOM | Gravity.END;
        gLp.rightMargin = dp(10);
        gLp.bottomMargin = dp(92);
        rootView.addView(gear, gLp);

        setContentView(rootView);
        web.loadUrl(url);
    }

    private View buildLoading() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setGravity(Gravity.CENTER);
        box.setBackgroundColor(BG);

        ImageView pig = new ImageView(this);
        int id = getResources().getIdentifier("loading_pig", "drawable", getPackageName());
        if (id != 0) pig.setImageResource(id);
        box.addView(pig, new LinearLayout.LayoutParams(dp(96), dp(96)));

        TextView t = new TextView(this);
        t.setText("正在连大肥猪…");
        t.setTextColor(MUTED);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        t.setLetterSpacing(0.06f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(14);
        box.addView(t, lp);
        return box;
    }

    private TextView buildGear() {
        TextView g = new TextView(this);
        g.setText("\u2699\uFE0E");
        g.setTextColor(BRASS);
        g.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        g.setGravity(Gravity.CENTER);
        g.setBackground(roundRect(0xE6141518, 0x66C9A26B, 20));
        g.setAlpha(0.42f);
        g.setElevation(dp(6));
        g.setOnClickListener(v -> showSettings());
        g.setOnLongClickListener(v -> {
            if (web != null) {
                web.reload();
                toast("刷新");
            }
            return true;
        });
        return g;
    }

    private void configure(WebView w) {
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setBuiltInZoomControls(false);
        s.setDisplayZoomControls(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setCacheMode(WebSettings.LOAD_DEFAULT);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(true);
        s.setUserAgentString(s.getUserAgentString() + " DafeizhuApp/1.0");

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);

        w.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return handleUrl(request.getUrl());
            }

            @SuppressWarnings("deprecation")
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String url) {
                return handleUrl(Uri.parse(url));
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                if (progress != null) progress.setVisibility(View.VISIBLE);
                if (loadingOverlay != null) {
                    loadingOverlay.setVisibility(View.VISIBLE);
                    view.removeCallbacks(hideLoading);
                    view.postDelayed(hideLoading, 6000);
                }
            }

            @Override
            public void onPageCommitVisible(WebView view, String url) {
                if (loadingOverlay != null) {
                    view.removeCallbacks(hideLoading);
                    loadingOverlay.setVisibility(View.GONE);
                }
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (progress != null) progress.setVisibility(View.GONE);
                if (loadingOverlay != null) {
                    view.removeCallbacks(hideLoading);
                    loadingOverlay.setVisibility(View.GONE);
                }
            }

            @Override
            public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                if (request.isForMainFrame()) {
                    if (loadingOverlay != null) loadingOverlay.setVisibility(View.GONE);
                    if (progress != null) progress.setVisibility(View.GONE);
                    showError(request.getUrl().toString());
                }
            }
        });

        chrome = new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progress != null) {
                    progress.setProgress(newProgress);
                    progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView view, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (fileCallback != null) fileCallback.onReceiveValue(null);
                fileCallback = callback;
                try {
                    Intent intent = params.createIntent();
                    startActivityForResult(intent, REQ_FILE);
                    return true;
                } catch (Exception e) {
                    fileCallback = null;
                    return false;
                }
            }

            @Override
            public void onPermissionRequest(PermissionRequest request) {
                try {
                    request.grant(request.getResources());
                } catch (Exception ignored) {
                    request.deny();
                }
            }

            @Override
            public void onShowCustomView(View view, CustomViewCallback callback) {
                if (customView != null) {
                    callback.onCustomViewHidden();
                    return;
                }
                customView = view;
                customCallback = callback;
                customContainer = new FrameLayout(MainActivity.this);
                customContainer.setBackgroundColor(0xFF000000);
                customContainer.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                decor.addView(customContainer, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                hideSystemUi();
            }

            @Override
            public void onHideCustomView() {
                if (customView == null) return;
                FrameLayout decor = (FrameLayout) getWindow().getDecorView();
                if (customContainer != null) decor.removeView(customContainer);
                customContainer = null;
                customView = null;
                if (customCallback != null) customCallback.onCustomViewHidden();
                customCallback = null;
                getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                showSystemUi();
            }
        };
        w.setWebChromeClient(chrome);

        w.setDownloadListener(new DownloadListener() {
            @Override
            public void onDownloadStart(String url, String userAgent, String contentDisposition,
                                        String mimeType, long contentLength) {
                if (Build.VERSION.SDK_INT <= 28
                        && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        != PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE);
                    toast("允许存储权限后，再点一次下载");
                    return;
                }
                try {
                    String name = URLUtil.guessFileName(url, contentDisposition, mimeType);
                    DownloadManager.Request req = new DownloadManager.Request(Uri.parse(url));
                    req.setMimeType(mimeType);
                    req.addRequestHeader("User-Agent", userAgent);
                    String cookie = CookieManager.getInstance().getCookie(url);
                    if (cookie != null) req.addRequestHeader("Cookie", cookie);
                    req.setTitle(name);
                    req.setDescription("大肥猪 · 下载");
                    req.setNotificationVisibility(
                            DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                    req.setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name);
                    DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
                    if (dm != null) {
                        dm.enqueue(req);
                        toast("已加入下载：" + name);
                    }
                } catch (Exception e) {
                    toast("这个下载接不住，可以在电脑上下");
                }
            }
        });
    }

    private boolean handleUrl(Uri uri) {
        if (uri == null) return false;
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (scheme.equals("dafeizhu")) {
            showSettings();
            return true;
        }
        if (scheme.equals("http") || scheme.equals("https")) {
            String host = uri.getHost();
            if (host != null && host.equalsIgnoreCase(serverHost)) return false;
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, uri));
            } catch (Exception e) {
                toast("没有能打开这个链接的应用");
            }
            return true;
        }
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, uri));
        } catch (Exception e) {
            toast("这个链接手机接不住");
        }
        return true;
    }

    private void showError(String failedUrl) {
        String safe = failedUrl == null ? currentUrl : failedUrl;
        String html = "<!doctype html><html><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1'>"
                + "<style>"
                + "html,body{height:100%;margin:0;background:#0b0c0e;color:#efe9df;"
                + "font-family:-apple-system,'PingFang SC',sans-serif}"
                + ".box{min-height:100%;display:flex;flex-direction:column;justify-content:center;"
                + "padding:0 28px;box-sizing:border-box}"
                + ".pig{font-size:54px;line-height:1;margin-bottom:18px}"
                + "h1{font-size:24px;margin:0 0 10px;letter-spacing:.04em}"
                + "p{font-size:13px;color:#8c8b84;line-height:1.8;margin:0 0 18px;word-break:break-all}"
                + "ul{font-size:12px;color:#6e6c65;line-height:2;padding-left:18px;margin:0 0 26px}"
                + "a.btn{display:block;text-align:center;background:#c9a26b;color:#0b0c0e;"
                + "text-decoration:none;font-weight:600;font-size:15px;padding:14px;border-radius:12px}"
                + "a.lnk{display:block;text-align:center;color:#c9a26b;text-decoration:none;"
                + "font-size:12px;margin-top:14px}"
                + "</style></head><body><div class='box'>"
                + "<div class='pig'>🐷</div>"
                + "<h1>没连上大肥猪</h1>"
                + "<p>" + escape(safe) + "</p>"
                + "<ul><li>电脑上的大肥猪还在运行吗</li>"
                + "<li>手机和电脑在同一个 Wi-Fi 吗</li>"
                + "<li>地址和端口 8890 对不对</li></ul>"
                + "<a class='btn' href='" + escape(safe) + "'>重试</a>"
                + "<a class='lnk' href='dafeizhu://settings'>换一个服务器地址</a>"
                + "</div></body></html>";
        web.loadDataWithBaseURL(null, html, "text/html", "utf-8", null);
    }

    // ───────────────────────── 设置 ─────────────────────────

    private void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(8), dp(22), dp(4));

        TextView label = new TextView(this);
        label.setText("服务器地址");
        label.setTextColor(MUTED);
        label.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(label);

        final EditText input = new EditText(this);
        input.setText(currentUrl.isEmpty() ? prefs.getString(KEY_URL, DEFAULT_URL) : currentUrl);
        input.setHint("http://192.168.x.x:8890/");
        input.setHintTextColor(DIM);
        input.setTextColor(IVORY);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        input.setSingleLine(true);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_VARIATION_URI);
        input.setBackground(roundRect(PANEL, 0x66C9A26B, 10));
        input.setPadding(dp(12), dp(11), dp(12), dp(11));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        box.addView(input, ilp);

        TextView tip = new TextView(this);
        tip.setText("手机与电脑需在同一个 Wi-Fi。保存后会立即重载。");
        tip.setTextColor(DIM);
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(8);
        box.addView(tip, tlp);

        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("连接设置")
                .setView(box)
                .setPositiveButton("保存", null)
                .setNegativeButton("取消", null)
                .setNeutralButton("刷新", null)
                .create();
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String url = normalize(input.getText().toString());
                if (url == null) {
                    toast("地址不对，检查一下再试");
                    return;
                }
                prefs.edit().putString(KEY_URL, url).apply();
                if (web == null) {
                    loadSite(url);
                } else {
                    currentUrl = url;
                    serverHost = Uri.parse(url).getHost();
                    web.loadUrl(url);
                }
                dialog.dismiss();
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                if (web != null) web.reload();
                dialog.dismiss();
            });
        });
        dialog.show();
    }

    // ───────────────────────── 生命周期 ─────────────────────────

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_FILE) return;
        if (fileCallback == null) return;
        Uri[] result = null;
        if (resultCode == RESULT_OK && data != null) {
            if (data.getClipData() != null) {
                int count = data.getClipData().getItemCount();
                List<Uri> list = new ArrayList<>();
                for (int i = 0; i < count; i++) list.add(data.getClipData().getItemAt(i).getUri());
                result = list.toArray(new Uri[0]);
            } else if (data.getData() != null) {
                result = new Uri[]{data.getData()};
            }
        }
        fileCallback.onReceiveValue(result);
        fileCallback = null;
    }

    @Override
    public void onBackPressed() {
        if (customView != null) {
            if (chrome != null) chrome.onHideCustomView();
            return;
        }
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            web.loadUrl("about:blank");
            web.destroy();
            web = null;
        }
        super.onDestroy();
    }

    // ───────────────────────── 小工具 ─────────────────────────

    private String normalize(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
        Uri uri;
        try {
            uri = Uri.parse(s);
        } catch (Exception e) {
            return null;
        }
        if (uri.getHost() == null || uri.getHost().isEmpty()) return null;
        Uri.Builder b = uri.buildUpon();
        if (uri.getPort() == -1) b.encodedAuthority(uri.getHost() + ":8890");
        String path = uri.getPath();
        if (path == null || path.isEmpty()) b.path("/");
        String out = b.build().toString();
        if (!out.endsWith("/")) out += "/";
        return out;
    }

    private GradientDrawable roundRect(int fill, int stroke, float radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.RECTANGLE);
        d.setColor(fill);
        d.setCornerRadius(dp(radiusDp));
        if (stroke != 0) d.setStroke(dp(1), stroke);
        return d;
    }

    private int dp(float v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    private void hideSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_LAYOUT_STABLE);
    }

    private void showSystemUi() {
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
    }

    private String escape(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }
}
