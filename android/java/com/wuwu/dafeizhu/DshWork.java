package com.wuwu.dafeizhu;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * DSH「正在干活」状态。
 *
 * 数据源不是页面，而是 DSH 自己的网关：POST /api/session/list 返回每个会话的 running。
 * 这样即使 WebView 已经回到客厅、甚至 App 退到后台，任务开始/结束都能被看见——
 * 灵动岛和完成通知都靠它，不依赖页面还开着。
 */
final class DshWork {

    private static final String TAG = "dafeizhu-dshwork";

    static final String PREF_ISLAND = "dsh_island";
    static final String PREF_NOTIFY = "dsh_notify";

    private static volatile boolean working = false;
    private static volatile long startedAt = 0;
    private static volatile long doneAt = 0;
    private static volatile int doneSeconds = 0;
    private static volatile String title = "";
    private static volatile String doneTitle = "";
    private static volatile String sessionId = "";
    private static volatile int runningCount = 0;
    private static volatile String workKey = "";

    private static volatile boolean polling = false;
    private static volatile int pollPort = 0;
    private static Thread thread;
    private static Context app;

    private static final Map<String, Long> since = new LinkedHashMap<String, Long>();
    private static final Map<String, String> runningTitles = new LinkedHashMap<String, String>();

    private DshWork() {}

    static boolean isWorking() { return working; }
    static long startedAt() { return startedAt; }
    static long doneAt() { return doneAt; }
    static int doneSeconds() { return doneSeconds; }
    static String title() { return title; }
    static String doneTitle() { return doneTitle; }
    static String sessionId() { return sessionId; }
    static int runningCount() { return runningCount; }

    static int elapsedSeconds() {
        if (!working || startedAt <= 0) return 0;
        return (int) Math.max(0, (System.currentTimeMillis() - startedAt) / 1000);
    }

    /** 灵动岛要不要出现：干活时一直显示；干完后留一小会儿给结果卡。 */
    static boolean showing() {
        if (working) return !RoomWebActivity.isDshForeground();
        if (doneAt <= 0) return false;
        if (System.currentTimeMillis() - doneAt > 9000) return false;
        // 人就在 DSH 页面里，页面自己会说，不再盖一层
        return !RoomWebActivity.isDshForeground();
    }

    static boolean prefBool(Context c, String key, boolean def) {
        try {
            SharedPreferences sp = c.getSharedPreferences("dfz", 0);
            return sp.getBoolean(key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    static void setPrefBool(Context c, String key, boolean v) {
        try { c.getSharedPreferences("dfz", 0).edit().putBoolean(key, v).apply(); } catch (Throwable ignored) {}
    }

    static boolean islandEnabled(Context c) { return prefBool(c, PREF_ISLAND, true); }
    static boolean notifyEnabled(Context c) { return prefBool(c, PREF_NOTIFY, true); }

    /** 引擎就绪后挂上轮询；重复调用安全。port 是本地反代端口（自己会带 cookie）。 */
    static void attach(Context ctx, int port) {
        if (port <= 0) return;
        app = ctx.getApplicationContext();
        pollPort = port;
        // 上一次进程被干掉时可能留下「DSH 工作中」的常驻通知，先清掉
        try { DshNotify.cancelWork(app); } catch (Throwable ignored) {}
        if (polling) return;
        polling = true;
        thread = new Thread(new Runnable() {
            @Override public void run() {
                int fails = 0;
                while (polling) {
                    String body = request(pollPort);
                    if (body != null) {
                        fails = 0;
                        try { parse(body); } catch (Throwable t) { Log.w(TAG, "parse", t); }
                    } else if (++fails == 3) {
                        Log.w(TAG, "session/list 连续失败，继续重试");
                    }
                    try { Thread.sleep(fails > 6 ? 6000 : 1500); } catch (InterruptedException ignored) { }
                }
            }
        }, "dsh-work-poll");
        thread.setDaemon(true);
        thread.start();
    }

    /** 引擎停了：把状态收干净，岛和通知别留残留。 */
    static void detach() {
        polling = false;
        working = false;
        workKey = "";
        if (app != null) { try { DshNotify.cancelWork(app); } catch (Throwable ignored) {} }
        runningCount = 0;
        startedAt = 0;
        doneAt = 0;
        title = "";
        sessionId = "";
        synchronized (since) { since.clear(); }
        synchronized (runningTitles) { runningTitles.clear(); }
        try { IslandService.ensure(app); } catch (Throwable ignored) {}
    }

    private static String request(int port) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("http://127.0.0.1:" + port + "/api/session/list").openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(4000);
            c.setReadTimeout(6000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            c.setRequestProperty("Accept", "application/json");
            String body = "{\"type\":\"client-request\",\"rpcId\":\"dfz-work-" + System.currentTimeMillis()
                    + "\",\"method\":\"session/list\",\"payload\":{\"args\":{\"_request\":{}}}}";
            byte[] bytes = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(bytes.length);
            java.io.OutputStream os = c.getOutputStream();
            os.write(bytes);
            os.flush();
            os.close();
            int code = c.getResponseCode();
            if (code != 200) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static void parse(String body) throws Exception {
        JSONObject root = new JSONObject(body);
        JSONObject result = root.optJSONObject("result");
        if (result == null || !result.optBoolean("ok", false)) return;
        JSONObject value = result.optJSONObject("value");
        if (value == null) return;
        JSONArray items = value.optJSONArray("items");
        if (items == null) return;

        LinkedHashMap<String, String> running = new LinkedHashMap<String, String>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject it = items.optJSONObject(i);
            if (it == null || !it.optBoolean("running", false)) continue;
            String id = it.optString("sessionId", "");
            String t = "";
            JSONObject p = it.optJSONObject("projections");
            if (p != null) {
                JSONObject vals = p.optJSONObject("values");
                if (vals != null) t = vals.optString("title", "");
            }
            if (t.isEmpty()) t = "DSH 任务";
            running.put(id, t);
        }

        long now = System.currentTimeMillis();
        boolean completed = false;
        boolean ended = false;
        String finishedTitle = "";
        long finishedStart = 0;

        synchronized (since) {
            for (Map.Entry<String, String> e : running.entrySet()) {
                if (!since.containsKey(e.getKey())) since.put(e.getKey(), now);
                runningTitles.put(e.getKey(), e.getValue());
            }
            ArrayList<String> gone = new ArrayList<String>();
            for (String id : since.keySet()) {
                if (!running.containsKey(id)) gone.add(id);
            }
            for (String id : gone) {
                Long st = since.remove(id);
                if (st != null && st > 0) {
                    completed = true;
                    finishedStart = st;
                    String t = runningTitles.remove(id);
                    if (t != null && !t.isEmpty()) finishedTitle = t;
                }
            }
        }

        boolean was = working;
        if (!running.isEmpty()) {
            String first = running.values().iterator().next();
            title = running.size() > 1 ? first + " 等 " + running.size() + " 个任务" : first;
            sessionId = running.keySet().iterator().next();
            runningCount = running.size();
            working = true;
            doneAt = 0;
            if (!was || startedAt <= 0) {
                startedAt = now;
                // 新一轮开始，清掉上一轮的完成态
                doneTitle = "";
                doneSeconds = 0;
            }
            // 状态栏小猪：任务名变了就刷新一次，别每秒重建通知
            if (app != null && !title.equals(workKey)) {
                workKey = title;
                try { DshNotify.working(app, title); } catch (Throwable t) { Log.w(TAG, "workNotify", t); }
            }
        } else if (working) {
            working = false;
            ended = true;
            workKey = "";
            if (app != null) { try { DshNotify.cancelWork(app); } catch (Throwable ignored) {} }
            runningCount = 0;
            doneAt = now;
            doneTitle = (completed && !finishedTitle.isEmpty()) ? finishedTitle : title;
            doneSeconds = (int) Math.max(1, (now - (finishedStart > 0 ? finishedStart : startedAt)) / 1000);
            if (doneTitle.isEmpty()) doneTitle = "DSH 任务";
            startedAt = 0;
        }

        if ((completed || ended) && !working && doneAt > 0) {
            postDone();
        } else {
            try { IslandService.ensure(app); } catch (Throwable ignored) {}
        }
    }

    private static void postDone() {
        Context c = app;
        if (c == null) { Log.w(TAG, "postDone: no ctx"); return; }
        Log.i(TAG, "postDone: " + doneTitle + " / " + doneSeconds + "s / notify=" + notifyEnabled(c));
        try { IslandService.ensure(c); } catch (Throwable ignored) {}
        if (!notifyEnabled(c)) return;
        try { DshNotify.done(c, doneTitle, doneSeconds); } catch (Throwable t) { Log.w(TAG, "notify", t); }
    }

    static String statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("working", working);
            o.put("title", title);
            o.put("sessionId", sessionId);
            o.put("count", runningCount);
            o.put("elapsed", elapsedSeconds());
            o.put("doneTitle", doneTitle);
            o.put("doneSeconds", doneSeconds);
            o.put("sinceDone", doneAt <= 0 ? -1 : (System.currentTimeMillis() - doneAt) / 1000);
        } catch (Throwable ignored) {}
        return o.toString();
    }
}
