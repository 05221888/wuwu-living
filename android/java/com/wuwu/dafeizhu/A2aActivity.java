package com.wuwu.dafeizhu;

import android.app.Activity;
import android.os.Bundle;
import android.view.ViewGroup;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

/**
 * Agent2API 面板：模型切换 / 账号状态 / 签到情况。
 *
 * 页面从本地 PhoneServer 拿（http://127.0.0.1:{port}/panel?k=token），
 * 与网关同源，页面里的 /a2a/* 请求由 PhoneServer 反代到 3065 并注入 key。
 */
public class A2aActivity extends Activity {
    private WebView web;
    private int lastPort = 0;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        getWindow().setStatusBarColor(0xFFFBF7F2);
        getWindow().setNavigationBarColor(0xFFFBF7F2);
        int vis = android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
        if (android.os.Build.VERSION.SDK_INT >= 26) {
            vis |= android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
        }
        getWindow().getDecorView().setSystemUiVisibility(vis);

        int port = PhoneServer.portNo();
        if (port <= 0) port = PhoneServer.start(this);

        web = new WebView(this);
        web.setBackgroundColor(0xFFFBF7F2);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setCacheMode(WebSettings.LOAD_NO_CACHE);
        s.setTextZoom(100);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        }
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            s.setForceDark(WebSettings.FORCE_DARK_OFF);
        }
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void close() {
                runOnUiThread(new Runnable() {
                    @Override public void run() { finish(); }
                });
            }
        }, "Panel");
        setContentView(web, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        if (port > 0) {
            lastPort = port;
            web.loadUrl("http://127.0.0.1:" + port + "/panel?k=" + PhoneServer.token());
        } else {
            web.loadData("<html><body style='background:#FBF7F2;font-family:sans-serif;padding:32px;color:#8A7A6B'>"
                    + "<h3>本地服务没起来</h3><p>回到 DSH 让它重启一次再试。</p></body></html>",
                    "text/html; charset=utf-8", "utf-8");
        }
    }

    @Override protected void onResume() {
        super.onResume();
        // DSH 重启过的话本地服务会换端口，这里跟着重新挂一次
        int p = PhoneServer.portNo();
        if (web != null && p > 0 && p != lastPort) {
            lastPort = p;
            web.loadUrl("http://127.0.0.1:" + p + "/panel?k=" + PhoneServer.token());
        }
    }

    @Override public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override protected void onDestroy() {
        if (web != null) {
            try { web.destroy(); } catch (Throwable ignored) { }
            web = null;
        }
        super.onDestroy();
    }
}
