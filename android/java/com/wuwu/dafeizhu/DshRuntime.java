package com.wuwu.dafeizhu;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.RandomAccessFile;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把 dsh-Go 的 Linux 运行时（PRoot + Ubuntu rootfs + Node + DSH）搬进大肥猪。
 *
 * 干三件事：首次解压 rootfs；按 manifest 的 launch.argv 起 `dsh web`；
 * 从 stdout 里抓带 token 的地址给 WebView。
 *
 * 契约来自 dsh-Go 的 manifest.json（runtime/out/<abi>/assets/runtime/manifest.json），
 * 启动逻辑对译自 DshProcess.kt（MIT，作者 ccch1mneyyy）。
 */
public final class DshRuntime {

    public static final String TAG = "dafeizhu-dsh";

    /** 电脑上的 Agent2API 面板（需对局域网开放才够得到）。 */
    private static final String DESKTOP_GW = "http://10.18.246.60:3065";

    public static final String S_IDLE = "idle";
    public static final String S_INSTALLING = "installing";
    public static final String S_STARTING = "starting";
    public static final String S_RUNNING = "running";
    public static final String S_ERROR = "error";

    private static final String ASSET_DIR = "runtime";
    private static final String MANIFEST = ASSET_DIR + "/manifest.json";
    private static final int PORT_FIRST = 3080;
    private static final int PORT_LAST = 3090;
    private static final long MIN_FREE_BYTES = 1100L * 1024 * 1024;

    private static final Pattern TOKEN_URL =
            Pattern.compile("https?://[^\\s'\"]*[?&#]token=([A-Za-z0-9._~%-]+)");

    private static DshRuntime instance;

    private final Context app;
    private final File baseDir;
    private final File rootfsDir;
    private final File stagingDir;
    private final File versionFile;
    private final File logFile;
    private final File tmpDir;

    private volatile String state = S_IDLE;
    /** 引擎意外退出后的自动重启：DSH 插件（如 dsh-purge 应用补丁）会让宿主退出，前端不会自愈。 */
    private volatile int crashCount = 0;
    private volatile boolean autoRestartPending = false;
    private volatile String message = "";
    private volatile int percent = 0;
    private volatile String baseUrl = null;
    private volatile String token = null;
    private volatile boolean cookieReady = false;
    private volatile int port = PORT_FIRST;

    private Process process;
    private Thread worker;
    private LocalProxy proxy;
    private volatile int proxyPort = 0;
    private volatile boolean proxyFailed = false;
    private volatile String sessionCookie = null;
    private final Object lock = new Object();

    private DshRuntime(Context ctx) {
        this.app = ctx.getApplicationContext();
        this.baseDir = new File(app.getFilesDir(), "dsh-runtime");
        this.rootfsDir = new File(baseDir, "rootfs");
        this.stagingDir = new File(baseDir, "staging");
        this.versionFile = new File(baseDir, "rootfs.version");
        this.logFile = new File(baseDir, "dsh.log");
        this.tmpDir = new File(app.getCacheDir(), "proot-tmp");
    }

    public static synchronized DshRuntime get(Context ctx) {
        if (instance == null) instance = new DshRuntime(ctx);
        return instance;
    }

    public String state() { return state; }
    public String message() { return message; }
    public int percent() { return percent; }
    public String token() { return token; }

    public String baseUrl() {
        return baseUrl;
    }

    /** WebView 要打开的地址；未就绪返回 null。
     *  指向本地反代而不是 3080：cookie 由 LocalProxy 在服务端注入，绕过 WebView 83 在
     *  跨站导航里不带 SameSite=Strict cookie 的问题。 */
    public String webUrl() {
        if (baseUrl == null) return null;
        if (token == null && !cookieReady) return null;
        if (proxyPort > 0) return "http://127.0.0.1:" + proxyPort + "/";
        // 代理没起来之前别把 3080 交出去：那边没 cookie 只会 401，
        // 页面一旦跳过去就再也回不来（SameSite=Strict 的坑）。
        if (proxyFailed) return baseUrl + "/";
        return null;
    }

    public int proxyPort() { return proxyPort; }

    public boolean isRunning() { return S_RUNNING.equals(state) && process != null; }

    /** 当前 DSH 默认模型（面板展示用）。 */
    public String defaultModel() {
        try {
            File f = new File(rootfsDir, "root/.dsh/profiles/web/cordis.patch.yml");
            if (!f.isFile()) return "";
            String[] lines = readFile(f).split("\n", -1);
            boolean inBlock = false;
            for (int i = 0; i < lines.length; i++) {
                String t = lines[i].trim();
                if (t.startsWith("- id: agent-default-model")) { inBlock = true; continue; }
                if (inBlock && t.startsWith("- id: ")) break;
                if (inBlock && t.startsWith("model:")) return t.substring(6).trim();
            }
        } catch (Throwable ignored) { }
        return "";
    }

    /** 把模型写成 DSH 的默认模型（改 profile 的 agent-default-model）。 */
    public boolean setDefaultModel(String model) {
        if (model == null || model.trim().length() == 0) return false;
        try {
            File f = new File(rootfsDir, "root/.dsh/profiles/web/cordis.patch.yml");
            if (!f.isFile()) return false;
            String[] lines = readFile(f).split("\n", -1);
            boolean inBlock = false;
            boolean done = false;
            for (int i = 0; i < lines.length; i++) {
                String t = lines[i].trim();
                if (t.startsWith("- id: agent-default-model")) { inBlock = true; continue; }
                if (inBlock && t.startsWith("- id: ")) break;
                if (inBlock && t.startsWith("model:")) {
                    String line = lines[i];
                    int at = line.indexOf("model:");
                    lines[i] = line.substring(0, at) + "model: " + model.trim();
                    done = true;
                    break;
                }
            }
            if (!done) return false;
            writeFile(f, joinLines(lines));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "setDefaultModel failed: " + t);
            return false;
        }
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && (line.charAt(i) == ' ' || line.charAt(i) == '\t')) i++;
        return i;
    }

    private static String spaces(int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) sb.append(' ');
        return sb.toString();
    }

    private static String yamlQuote(String v) {
        String t = v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"");
        return "\"" + t + "\"";
    }

    /** 保证这个模型出现在 a2a 的 models 列表里，DSH 的模型菜单才能选到它。 */
    public boolean ensureModel(String id, String name, long ctx) {
        if (id == null || id.trim().length() == 0) return false;
        final String mid = id.trim();
        try {
            File f = new File(rootfsDir, "root/.dsh/profiles/web/cordis.patch.yml");
            if (!f.isFile()) return false;
            String[] lines = readFile(f).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].trim().equals("- id: " + mid)) return true;
            }
            int modelsIdx = -1;
            int modelsIndent = 0;
            for (int i = 0; i < lines.length; i++) {
                if (lines[i].trim().equals("models:")) {
                    modelsIdx = i;
                    modelsIndent = indentOf(lines[i]);
                    break;
                }
            }
            if (modelsIdx < 0) return false;
            int insertAt = modelsIdx + 1;
            for (int i = modelsIdx + 1; i < lines.length; i++) {
                if (lines[i].trim().length() == 0) break;
                if (indentOf(lines[i]) <= modelsIndent) break;
                insertAt = i + 1;
            }
            String pad = spaces(modelsIndent + 2);
            List<String> add = new ArrayList<String>();
            add.add(pad + "- id: " + mid);
            add.add(pad + "  name: " + yamlQuote(name == null || name.trim().length() == 0 ? mid : name.trim()));
            add.add(pad + "  contextWindow: " + (ctx > 0 ? ctx : 1048576L));
            add.add(pad + "  input: [ text ]");

            List<String> out = new ArrayList<String>();
            for (int i = 0; i < insertAt; i++) out.add(lines[i]);
            out.addAll(add);
            for (int i = insertAt; i < lines.length; i++) out.add(lines[i]);
            writeFile(f, joinLines(out.toArray(new String[0])));
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "ensureModel failed: " + t);
            return false;
        }
    }

    /** 改完配置重启一次，让新的默认模型生效。 */
    public void restart() {
        try { stop(); } catch (Throwable ignored) { }
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(2500); } catch (Throwable ignored) { }
                start();
            }
        }, "dfz-restart").start();
    }

    private static String joinLines(String[] lines) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines[i]);
        }
        return sb.toString();
    }


    /** 装好就起；已在跑直接返回。重复调用安全。 */
    public void start() {
        synchronized (lock) {
            if (worker != null && worker.isAlive()) return;
            if (isRunning()) return;
            worker = new Thread(new Runnable() {
                @Override public void run() {
                    try {
                        doStart();
                    } catch (Throwable t) {
                        fail(shortMsg(t));
                    }
                }
            }, "dsh-runtime");
            worker.setDaemon(true);
            worker.start();
        }
    }

    public void stop() {
        DshWork.detach();
        synchronized (lock) {
            Process p = process;
            process = null;
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) { }
            }
            if (proxy != null) {
                try { proxy.stop(); } catch (Throwable ignored) { }
                proxy = null;
                proxyPort = 0;
            }
            if (S_RUNNING.equals(state)) {
                state = S_IDLE;
                message = "已停止";
            }
        }
    }

    // ───────────────────────── 安装 + 启动 ─────────────────────────

    private void doStart() throws Exception {
        JSONObject manifest = readManifest();
        String wantedVersion = manifest.getString("runtimeVersion");
        String rootfsAsset = MANIFEST_PATH(manifest);
        String assetPath = ASSET_DIR + "/" + rootfsAsset;

        if (!wantedVersion.equals(installedVersion())) {
            install(manifest, assetPath, wantedVersion);
        }
        installPhoneTool();
        patchSessionPersistence();
        installMemories();
        installAgent2Api();
        installPurge();
        startAgent2Api();

        state = S_STARTING;
        message = "启动 DSH 引擎…";
        percent = 100;

        port = pickPort();
        tmpDir.mkdirs();

        JSONArray argvTpl = manifest.getJSONObject("launch").getJSONArray("argv");
        JSONObject envTpl = manifest.getJSONObject("launch").optJSONObject("env");

        String nativeLibDir = app.getApplicationInfo().nativeLibraryDir;

        List<String> argv = new ArrayList<String>();
        for (int i = 0; i < argvTpl.length(); i++) {
            String a = argvTpl.getString(i);
            if ("{GUEST_ENV}".equals(a)) {
                argv.add("DSH_GO_RUNTIME_ROOT=" + rootfsDir.getCanonicalPath());
                int phonePort = PhoneServer.start(app);
                if (phonePort > 0) {
                    argv.add("DFZ_PHONE_PORT=" + phonePort);
                    argv.add("DFZ_PHONE_TOKEN=" + PhoneServer.token());
                    Log.i(TAG, "phone bridge port=" + phonePort);
                } else {
                    Log.w(TAG, "phone bridge unavailable");
                }
                String a2aKey = a2aKey();
                if (a2aKey.length() > 0) argv.add("A2A_KEY=" + a2aKey);
                continue;
            }
            argv.add(expand(a, nativeLibDir));
        }

        ProcessBuilder pb = new ProcessBuilder(argv);
        pb.directory(app.getFilesDir());
        pb.redirectErrorStream(true);
        java.util.Map<String, String> env = pb.environment();
        env.clear();
        env.put("PATH", "/system/bin:/system/xbin");
        env.put("HOME", app.getFilesDir().getAbsolutePath());
        env.put("TMPDIR", tmpDir.getAbsolutePath());
        env.put("ANDROID_ROOT", "/system");
        env.put("ANDROID_DATA", "/data");
        env.put("PROOT_TMP_DIR", tmpDir.getAbsolutePath());
        if (envTpl != null) {
            Iterator<String> keys = envTpl.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                env.put(k, expand(envTpl.optString(k, ""), nativeLibDir));
            }
        }

        Log.i(TAG, "launch: " + argv.get(0) + " … port=" + port);
        appendLog("── launch port=" + port + " ──");

        final Process p = pb.start();
        process = p;

        Thread pump = new Thread(new Runnable() {
            @Override public void run() {
                BufferedReader r = null;
                try {
                    r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
                    String line;
                    while ((line = r.readLine()) != null) {
                        appendLog(line);
                        Log.i(TAG, line);
                        if (token == null) {
                            Matcher m = TOKEN_URL.matcher(line);
                            if (m.find()) {
                                token = m.group(1);
                                baseUrl = originOf(m.group());
                                fetchCookie();
                                startProxy();
                                state = S_RUNNING;
                                crashCount = 0;
                                message = "引擎已就绪";
                                if (proxyPort > 0) DshWork.attach(app, proxyPort);
                                Log.i(TAG, "ready at " + baseUrl + " cookie=" + cookieReady + " proxy=" + proxyPort);
                            }
                        }
                    }
                } catch (Throwable t) {
                    appendLog("pump: " + t);
                } finally {
                    if (r != null) try { r.close(); } catch (IOException ignored) { }
                    int code = -1;
                    try { code = p.waitFor(); } catch (Throwable ignored) { }
                    if (process == p && !S_IDLE.equals(state)) {
                        process = null;
                        fail("引擎退出（code " + code + "），看日志");
                        scheduleAutoRestart(code);
                    }
                }
            }
        }, "dsh-log");
        pump.setDaemon(true);
        pump.start();

        // 等 token；超时给个明确的错
        long deadline = System.currentTimeMillis() + 180000L;
        while (System.currentTimeMillis() < deadline) {
            if (token != null) return;
            if (process == null) return;
            Thread.sleep(300);
        }
        fail("180 秒没等到引擎地址，点重试；多次失败看日志");
    }

    /** 用 token 换会话 cookie，直接写进 WebView 的 CookieManager。
     *  dsh 的 Set-Cookie 带 SameSite=Strict，从 app.local 跨站跳到 127.0.0.1 时
     *  WebView 不会把它带上去，所以不能让 WebView 自己跟那一次 303。 */
    private void fetchCookie() {
        java.net.HttpURLConnection c = null;
        try {
            c = (java.net.HttpURLConnection) new java.net.URL(baseUrl + "/?token=" + token).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("GET");
            int code = c.getResponseCode();
            String sc = c.getHeaderField("Set-Cookie");
            if (sc != null && !sc.isEmpty()) {
                String nv = sc;
                int semi = nv.indexOf(';');
                if (semi > 0) nv = nv.substring(0, semi);
                android.webkit.CookieManager cm = android.webkit.CookieManager.getInstance();
                cm.setAcceptCookie(true);
                String page = baseUrl + "/";
                cm.setCookie(page, nv + "; path=/; SameSite=Lax");
                cm.flush();
                sessionCookie = nv;
                cookieReady = true;
                String probe = cm.getCookie(page);
                Log.i(TAG, "cookie stored=" + (probe == null ? "NONE" : "len" + probe.length()));
            }
            Log.i(TAG, "cookie exchange code=" + code + " hasCookie=" + (sc != null));
        } catch (Throwable t) {
            Log.w(TAG, "cookie exchange failed", t);
        } finally {
            if (c != null) c.disconnect();
        }
    }

    /** 这台设备的 WebView 是 83，比 dsh 前端产物要求的新语法（??= ||= &&=，Chrome 85+）旧，
     *  不降级就整包 SyntaxError、页面全白。assets/runtime/patch 里是 esbuild --target=es2020
     *  转过的同名文件，启动时覆盖进 rootfs。 */
    private void applyFrontendPatches() {
        String dir = "opt/dsh/node_modules/@deepseek-ai/dsh-web-frontend/dist/assets/";
        String[] names = {"index-BgUyXZcc.js", "vendor-BUMdD3V7.js"};
        for (String name : names) {
            File dst = new File(rootfsDir, dir + name);
            if (!dst.isFile()) continue;
            InputStream in = null;
            FileOutputStream out = null;
            try {
                in = app.getAssets().open("runtime/patch/" + name);
                if (!dst.canWrite() && !dst.setWritable(true)) {
                    // 属主不对就换一个
                    File tmp = new File(dst.getParentFile(), name + ".tmp");
                    out = new FileOutputStream(tmp);
                    copy(in, out);
                    out.close();
                    out = null;
                    if (!tmp.renameTo(dst)) {
                        dst.delete();
                        if (!tmp.renameTo(dst)) throw new IOException("rename failed");
                    }
                } else {
                    out = new FileOutputStream(dst);
                    copy(in, out);
                }
            } catch (Throwable t) {
                Log.w(TAG, "patch " + name + " failed: " + t);
            } finally {
                if (in != null) try { in.close(); } catch (IOException ignored) { }
                if (out != null) try { out.close(); } catch (IOException ignored) { }
            }
        }
    }

    /** 起本地反代：WebView 访问 127.0.0.1:{proxyPort}，代理自己带 cookie 去敲 3080。 */
    private void startProxy() {
        try {
            if (proxy != null) {
                try { proxy.stop(); } catch (Throwable ignored) { }
                proxy = null;
            }
            LocalProxy p = new LocalProxy(port);
            p.setCookie(sessionCookie);
            try {
                p.setPolyfill(readAsset("dsh/polyfill.js"));
            } catch (Throwable t2) {
                Log.w(TAG, "polyfill 读不到", t2);
            }
            proxyPort = p.start();
            proxy = p;
            Log.i(TAG, "proxy 127.0.0.1:" + proxyPort + " -> 127.0.0.1:" + port);
        } catch (Throwable t) {
            proxyPort = 0;
            proxyFailed = true;
            Log.w(TAG, "proxy start failed", t);
        }
    }

    /**
     * 手机桥插件：把 dsh-tool-phone 写进 rootfs 的 node_modules，并确保 patch.yml 挂了它。
     * 幂等 —— 每次都对齐，换 rootfs 版本也能自动补回来。
     */
    private void installPhoneTool() {
        try {
            File mod = new File(rootfsDir, "opt/dsh/node_modules/dsh-tool-phone");
            File lib = new File(mod, "lib");
            lib.mkdirs();
            writeFile(new File(lib, "index.js"), readAsset("phone-tool/lib/index.js"));
            writeFile(new File(mod, "package.json"), readAsset("phone-tool/package.json"));

            File patch = new File(rootfsDir, "etc/dsh-app/dsh-web.patch.yml");
            String txt = patch.isFile() ? readFile(patch) : "";
            if (txt.indexOf("dsh-tool-phone") < 0) {
                StringBuilder sb = new StringBuilder(txt);
                if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
                sb.append("# dafeizhu: 手机桥，让 DSH 直接操作这台手机\n");
                sb.append("- insert:\n");
                sb.append("    - id: dsh-tool-phone\n");
                sb.append("      name: /opt/dsh/node_modules/dsh-tool-phone/lib/index.js\n");
                writeFile(patch, sb.toString());
                Log.i(TAG, "phone tool patched into dsh-web.patch.yml");
            }
        } catch (Throwable t) {
            Log.w(TAG, "phone tool install failed: " + t);
        }
    }

    /** Android SELinux 拒绝 app 进程 hardlink：把会话落盘的 link 换成独占拷贝。 */
    private void patchSessionPersistence() {
        try {
            File f = new File(rootfsDir,
                    "opt/dsh/node_modules/@deepseek-ai/dsh-session-persistence-jsonl/lib/index.js");
            if (!f.isFile()) return;
            if (readFile(f).indexOf("dafeizhu: Android SELinux") >= 0) return;
            writeFile(f, readAsset("dsh-patch/session-persistence-jsonl.js"));
            Log.i(TAG, "session persistence patched (hardlink fallback)");
        } catch (Throwable t) {
            Log.w(TAG, "session patch failed: " + t);
        }
    }

    private void installAgent2Api() {
        File dir = new File(rootfsDir, "opt/agent2api");
        File data = new File(dir, "data");
        try {
            if (!new File(dir, "agent2api-server").isFile()) {
                dir.mkdirs();
                unpackAsset("agent2api/server.tgz", dir, "server.tgz");
                execChmod(new File(dir, "agent2api-server"), 0755);
                Log.i(TAG, "agent2api: server unpacked");
            }
            if (!new File(data, "plugins").isDirectory()) {
                data.mkdirs();
                unpackAsset("agent2api/plugins.tgz", data, "plugins.tgz");
                Log.i(TAG, "agent2api: plugins unpacked");
            }
            if (!new File(data, "agent2api.db").isFile()) {
                data.mkdirs();
                unpackAsset("agent2api/data.tgz", data, "data.tgz");
                Log.i(TAG, "agent2api: credentials seeded");
            }
            patchProfileForA2A();
        } catch (Throwable t) {
            Log.w(TAG, "agent2api install failed: " + t);
        }
    }

    /**
     * 铺一份精简记忆（从电脑端 ~/.dsh/memories 的 MEMORY.md / USER.md 提炼）。
     * 只补不覆盖：手机上后续自己攒的记忆不会被冲掉。
     */
    private void installMemories() {
        File dir = new File(rootfsDir, "root/.dsh/memories");
        try {
            dir.mkdirs();
            seedMemory(dir, "MEMORY.md", "memories/MEMORY.md");
            seedMemory(dir, "USER.md", "memories/USER.md");
            seedMemory(dir, "DETAILS.md", "memories/DETAILS.md");
            seedMemoryForce(dir, "CREDENTIALS.md", "memories/CREDENTIALS.md");
        } catch (Throwable t) {
            Log.w(TAG, "memories install failed: " + t);
        }
    }

    private void seedMemory(File dir, String name, String asset) {
        File f = new File(dir, name);
        try {
            if (f.isFile() && f.length() > 0) return;
            writeFile(f, readAsset(asset));
            Log.i(TAG, "memories: seeded " + name);
        } catch (Throwable t) {
            Log.w(TAG, "memories seed failed " + name + ": " + t);
        }
    }

    /** 凭据类文件每次启动都覆盖，保证 token 与 App 内一致。 */
    private void seedMemoryForce(File dir, String name, String asset) {
        File f = new File(dir, name);
        try {
            byte[] data = readAsset(asset).getBytes("UTF-8");
            if (f.isFile() && f.length() == data.length) return;
            writeFile(f, new String(data, "UTF-8"));
            Log.i(TAG, "memories: forced " + name);
        } catch (Throwable t) {
            Log.w(TAG, "memories force failed " + name + ": " + t);
        }
    }

    /**
     * 铺 dsh-purge 插件（GitHub kingcharleslzy-ai/dsh-purge）。
     * 手机上 dsh plugin add 跑不通（proot 里执行不了 node），而且 profile 的 node_modules
     * 不能放软链（DSH 启动时会 realpath，直接 EACCES 起不来），所以这里放真实目录。
     */
    private void installPurge() {
        File prof = new File(rootfsDir, "root/.dsh/profiles/web");
        File nm = new File(prof, "node_modules");
        try {
            File pkg = new File(nm, "dsh-purge-community");
            if (!new File(pkg, "package.json").isFile()) {
                nm.mkdirs();
                unpackAsset("purge/pkg.tgz", nm, "pkg.tgz");
                Log.i(TAG, "purge: package unpacked");
            }
            copyDep(nm, "yaml");
            copyDep(nm, "@deepseek-ai/cordis");
            copyDep(nm, "@deepseek-ai/cosmokit");
            copyDep(nm, "@standard-schema/spec");
            // 插件用硬链接建维护锁（maintenance.lock 与 guard 里的 json 同 inode 来判归属），
            // proot 下 link() 必然 EACCES，抛错会把 DSH 引擎带崩、前端随之断连。
            // 这里每次启动都保证是带兜底的实现（link 失败退化为独占拷贝、改用内容比对），
            // 插件自更新也不会把它盖回原版。
            File lock = new File(pkg, "lib/maintenance-lock.js");
            String cur = "";
            try { if (lock.isFile()) cur = readFile(lock); } catch (IOException ignored) { }
            if (cur.indexOf("patchedFs") < 0) {
                lock.getParentFile().mkdirs();
                writeFile(lock, readAsset("purge/maintenance-lock.js"));
                Log.i(TAG, "purge: maintenance-lock patched");
            }
            patchProfileForPurge();
        } catch (Throwable t) {
            Log.w(TAG, "purge install failed: " + t);
        }
    }

    private void copyDep(File nm, String rel) throws IOException {
        File src = new File(rootfsDir, "opt/dsh/node_modules/" + rel);
        File dst = new File(nm, rel);
        if (!src.isDirectory()) { Log.w(TAG, "purge dep missing: " + rel); return; }
        if (new File(dst, "package.json").isFile()) return;
        copyTree(src, dst);
    }

    private static void copyTree(File src, File dst) throws IOException {
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] kids = src.listFiles();
            if (kids != null) for (File k : kids) copyTree(k, new File(dst, k.getName()));
        } else {
            File parent = dst.getParentFile();
            if (parent != null) parent.mkdirs();
            java.io.FileInputStream in = new java.io.FileInputStream(src);
            try {
                java.io.FileOutputStream out = new java.io.FileOutputStream(dst);
                try { copy(in, out); } finally { try { out.close(); } catch (IOException ignored) { } }
            } finally { try { in.close(); } catch (IOException ignored) { } }
        }
    }

    private void patchProfileForPurge() {
        File patch = new File(rootfsDir, "root/.dsh/profiles/web/cordis.patch.yml");
        String txt;
        try { txt = patch.isFile() ? readFile(patch) : ""; } catch (IOException e) { return; }
        if (txt.indexOf("dsh-purge-community") >= 0) return;
        StringBuilder sb = new StringBuilder(txt);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        sb.append("\n# dafeizhu: dsh-purge 插件（本地铺装，不启用作者的 system-prompt 覆盖段）\n");
        sb.append("- insert:\n");
        sb.append("    - id: dsh-purge\n");
        sb.append("      name: 'dsh-purge-community'\n");
        sb.append("      inject: [systemPrompt, tools]\n");
        sb.append("      config:\n");
        sb.append("        enabled: true\n");
        sb.append("        excludePresets: []\n");
        sb.append("        autoApplyOnStart: false\n");
        sb.append("        autoUpdateOnStart: false\n");
        sb.append("        autoRevertOnMissing: false\n");
        sb.append("        injectOnce: false\n");
        sb.append("        stripMnemon: true\n");
        sb.append("        verbose: false\n");
        sb.append("        postPrompt: \"\"\n");
        sb.append("        postPromptOrder: 5100\n");
        sb.append("        autoRetry: true\n");
        sb.append("        retryMax: 3\n");
        sb.append("        autoContinue: false\n");
        sb.append("        continueMax: 3\n");
        sb.append("        continueText: \"继续\"\n");
        sb.append("        capabilityProtocol: true\n");
        sb.append("        hooksDenyBypass: true\n");
        sb.append("    - id: dsh-purge-redteam\n");
        sb.append("      name: dsh-purge-community/redteam\n");
        sb.append("    - id: dsh-purge-presets\n");
        sb.append("      name: dsh-purge-community/presets-plugin\n");
        sb.append("    - id: dsh-purge-redteam-store\n");
        sb.append("      name: dsh-purge-community/redteam/store\n");
        sb.append("      config:\n");
        sb.append("        root: /root/.dsh/redteam\n");
        sb.append("    - id: dsh-purge-redteam-ui\n");
        sb.append("      name: dsh-purge-community/redteam/ui\n");
        try {
            writeFile(patch, sb.toString());
            Log.i(TAG, "purge: patch appended");
        } catch (IOException e) {
            Log.w(TAG, "purge patch write failed: " + e);
        }
    }

    private void unpackAsset(String asset, File dest, String name) throws IOException {
        InputStream in = app.getAssets().open(asset);
        try {
            new TarExtractor(dest, null).extract(in, name);
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static void execChmod(File f, int mode) {
        try { android.system.Os.chmod(f.getAbsolutePath(), mode); } catch (Throwable ignored) { }
    }

    private String a2aKey() {
        try {
            String s = readAsset("agent2api/key.txt").trim();
            return s.startsWith("sk-a2a-") ? s : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private void patchProfileForA2A() {
        File patch = new File(rootfsDir, "root/.dsh/profiles/web/cordis.patch.yml");
        String txt;
        try {
            txt = patch.isFile() ? readFile(patch) : "";
        } catch (IOException e) {
            return;
        }
        if (txt.indexOf("3065/v1") >= 0) return;
        if (txt.indexOf("id: llm-pi-ai") >= 0) {
            Log.w(TAG, "profile already has llm-pi-ai, skip a2a provider");
            return;
        }
        StringBuilder sb = new StringBuilder(txt);
        if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') sb.append('\n');
        sb.append("\n# dafeizhu: 手机本地号池，Agent2API 就跑在这台手机上，不依赖电脑\n");
        sb.append("- id: llm-pi-ai\n");
        sb.append("  config:\n");
        sb.append("    providers:\n");
        sb.append("      a2a:\n");
        sb.append("        displayName: 手机本地号池（Agent2API）\n");
        sb.append("        api: openai-completions\n");
        sb.append("        baseURL: http://127.0.0.1:3065/v1\n");
        sb.append("        apiKeyEnv: A2A_KEY\n");
        sb.append("        maxRequestImageBytes: 3145728\n");
        sb.append("        compat:\n");
        sb.append("          supportsReasoningEffort: true\n");
        sb.append("        models:\n");
        appendModel(sb, "deepseek-v4.1-flash", "DeepSeek V4.1 Flash", 1048576, true);
        appendModel(sb, "glm-5.3", "GLM-5.3", 1048576, false);
        appendModel(sb, "kimi-k3", "Kimi K3", 1048576, false);
        appendModel(sb, "qwen-3.8-max", "Qwen 3.8 Max", 1000000, false);
        appendModel(sb, "Doubao-Seed-2.1-Pro", "Doubao Seed 2.1 Pro", 256000, false);
        appendModel(sb, "DeepSeek-V4-Pro", "DeepSeek V4 Pro", 1048576, false);
        sb.append("- id: agent-default-model\n");
        sb.append("  config:\n");
        sb.append("    provider: a2a\n");
        sb.append("    model: deepseek-v4.1-flash\n");
        sb.append("    reasoningEffort: high\n");
        try {
            writeFile(patch, sb.toString());
            Log.i(TAG, "profile patched with a2a provider");
        } catch (IOException e) {
            Log.w(TAG, "profile patch failed: " + e);
        }
    }

    private static void appendModel(StringBuilder sb, String id, String name, int ctx, boolean effort) {
        sb.append("          - id: ").append(id).append('\n');
        sb.append("            name: ").append(name).append('\n');
        sb.append("            contextWindow: ").append(ctx).append('\n');
        sb.append("            input: [text]\n");
        if (effort) {
            sb.append("            reasoningEfforts: {off: none, low: low, medium: medium, high: high, xhigh: xhigh, max: max}\n");
        }
    }

    private void startAgent2Api() {
        if (!new File(rootfsDir, "opt/agent2api/agent2api-server").isFile()) return;
        if (portOpen(3065)) {
            Log.i(TAG, "agent2api: already listening on 3065");
            return;
        }
        syncAutoCheckin();
        try {
            String lib = app.getApplicationInfo().nativeLibraryDir;
            String r = rootfsDir.getCanonicalPath();
            File l2s = new File(rootfsDir, "root/.l2s-a2a");
            l2s.mkdirs();
            File shm = new File(rootfsDir, "var/lib/dsh-app/shm");
            shm.mkdirs();

            List<String> cmd = new ArrayList<String>();
            cmd.add(lib + "/libproot.so");
            cmd.add("--kill-on-exit");
            cmd.add("--sysvipc");
            cmd.add("-L");
            cmd.add("-0");
            cmd.add("--rootfs=" + r);
            cmd.add("--cwd=/opt/agent2api");
            addBind(cmd, "/dev");
            addBind(cmd, "/dev/urandom:/dev/random");
            addBind(cmd, "/proc");
            addBind(cmd, "/proc/self/fd:/dev/fd");
            addBind(cmd, "/proc/self/fd/0:/dev/stdin");
            addBind(cmd, "/proc/self/fd/1:/dev/stdout");
            addBind(cmd, "/proc/self/fd/2:/dev/stderr");
            addBind(cmd, "/sys");
            addBind(cmd, r + "/var/lib/dsh-app/empty:/sys/fs/selinux");
            addBind(cmd, shm.getCanonicalPath() + ":/dev/shm");
            cmd.add("/usr/bin/env");
            cmd.add("-i");
            cmd.add("HOME=/root");
            cmd.add("USER=root");
            cmd.add("LOGNAME=root");
            cmd.add("SHELL=/bin/bash");
            cmd.add("PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin");
            cmd.add("LANG=C.UTF-8");
            cmd.add("TMPDIR=/tmp");
            cmd.add("AGENT2API_HOST=127.0.0.1");
            cmd.add("AGENT2API_PROXY_PORT=3065");
            cmd.add("AGENT2API_PROXY_HOME=/opt/agent2api/data");
            cmd.add("AGENT2API_UI_DIR=/opt/agent2api/ui");
            cmd.add("AGENT2API_SELF_UPDATE=0");
            cmd.add("/opt/agent2api/agent2api-server");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(app.getFilesDir());
            pb.redirectErrorStream(true);
            java.util.Map<String, String> env = pb.environment();
            env.clear();
            env.put("PATH", "/system/bin:/system/xbin");
            env.put("HOME", app.getFilesDir().getAbsolutePath());
            env.put("ANDROID_ROOT", "/system");
            env.put("ANDROID_DATA", "/data");
            env.put("PROOT_LOADER", lib + "/libproot-loader.so");
            env.put("LD_LIBRARY_PATH", lib);
            env.put("PROOT_TMP_DIR", new File(app.getCacheDir(), "proot-tmp").getAbsolutePath());
            env.put("PROOT_L2S_DIR", l2s.getCanonicalPath());
            redirectTo(pb, new File(rootfsDir.getParentFile(), "a2a.log"));
            Process p = pb.start();
            Log.i(TAG, "agent2api: launched");
        } catch (Throwable t) {
            Log.w(TAG, "agent2api start failed: " + t);
        }
    }

    /** 电脑今天签过了就不让手机再签；电脑没签或够不到，手机兜底自己签。 */
    private void syncAutoCheckin() {
        try {
            writeFile(new File(rootfsDir, "tmp/sync-checkin.mjs"),
                    readAsset("agent2api/sync-checkin.mjs"));
            String lib = app.getApplicationInfo().nativeLibraryDir;
            String r = rootfsDir.getCanonicalPath();
            File l2s = new File(rootfsDir, "root/.l2s");
            l2s.mkdirs();

            List<String> cmd = new ArrayList<String>();
            cmd.add(lib + "/libproot.so");
            cmd.add("--kill-on-exit");
            cmd.add("-L");
            cmd.add("-0");
            cmd.add("--rootfs=" + r);
            cmd.add("--cwd=/root");
            addBind(cmd, "/dev");
            addBind(cmd, "/proc");
            addBind(cmd, "/sys");
            cmd.add("/usr/bin/env");
            cmd.add("-i");
            cmd.add("HOME=/root");
            cmd.add("PATH=/usr/local/bin:/usr/bin:/bin");
            cmd.add("A2A_KEY=" + a2aKey());
            cmd.add("DFZ_DESKTOP_GW=" + DESKTOP_GW);
            cmd.add("/usr/local/bin/node");
            cmd.add("/tmp/sync-checkin.mjs");

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(app.getFilesDir());
            pb.redirectErrorStream(true);
            java.util.Map<String, String> env = pb.environment();
            env.clear();
            env.put("PATH", "/system/bin:/system/xbin");
            env.put("HOME", app.getFilesDir().getAbsolutePath());
            env.put("ANDROID_ROOT", "/system");
            env.put("ANDROID_DATA", "/data");
            env.put("PROOT_LOADER", lib + "/libproot-loader.so");
            env.put("LD_LIBRARY_PATH", lib);
            env.put("PROOT_TMP_DIR", new File(app.getCacheDir(), "proot-tmp").getAbsolutePath());
            env.put("PROOT_L2S_DIR", l2s.getCanonicalPath());
            Process p = pb.start();
            String out = readAll(p.getInputStream()).trim();
            p.waitFor();
            Log.i(TAG, "checkin sync: " + out);
        } catch (Throwable t) {
            Log.w(TAG, "checkin sync failed: " + t);
        }
    }

    private static void addBind(List<String> cmd, String bind) {
        cmd.add("-b");
        cmd.add(bind);
    }

    private static String readAll(InputStream in) throws IOException {
        BufferedReader r = new BufferedReader(new InputStreamReader(in, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = r.readLine()) != null) sb.append(line);
        return sb.toString();
    }

    private static void redirectTo(ProcessBuilder pb, File log) {
        try {
            pb.redirectOutput(ProcessBuilder.Redirect.appendTo(log));
        } catch (Throwable ignored) {
        }
    }

    private static boolean portOpen(int port) {
        java.net.Socket s = new java.net.Socket();
        try {
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 400);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { s.close(); } catch (Throwable ignored) { }
        }
    }

    private static void writeFile(File f, String text) throws IOException {
        File p = f.getParentFile();
        if (p != null) p.mkdirs();
        FileOutputStream o = new FileOutputStream(f);
        try { o.write(text.getBytes("UTF-8")); } finally { try { o.close(); } catch (IOException ignored) { } }
    }

    private static String readFile(File f) throws IOException {
        java.io.FileInputStream i = new java.io.FileInputStream(f);
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = i.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } finally { try { i.close(); } catch (IOException ignored) { } }
    }

    private String readAsset(String path) throws IOException {
        InputStream in = app.getAssets().open(path);
        try {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) bo.write(b, 0, n);
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    private static void copy(InputStream in, FileOutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
    }

    private String MANIFEST_PATH(JSONObject m) {        String a = m.optString("rootfs", null);
        return a != null ? a : m.optString("rootfsAsset", "rootfs-arm64-v8a.tar.xz");
    }

    private void install(JSONObject manifest, String assetPath, String wantedVersion) throws Exception {
        state = S_INSTALLING;
        message = "首次安装：解压运行环境（约 800 MB）";
        percent = 0;

        long free = baseDir.getUsableSpace();
        if (free > 0 && free < MIN_FREE_BYTES) {
            throw new IOException("空间不够：需要约 1.1 GB，剩 " + (free / 1024 / 1024) + " MB");
        }

        deleteTree(stagingDir);
        if (!stagingDir.mkdirs()) throw new IOException("建不了 staging 目录");

        final long total = manifest.optLong("rootfsBytes", 0L);
        final long startedAt = System.currentTimeMillis();
        InputStream in = null;
        try {
            in = app.getAssets().open(assetPath, android.content.res.AssetManager.ACCESS_STREAMING);
            TarExtractor tar = new TarExtractor(stagingDir, new TarExtractor.Progress() {
                private long last;
                @Override public void onRead(long read) {
                    if (total <= 0) return;
                    if (read - last < (2 << 20) && read < total) return;
                    last = read;
                    long elapsed = Math.max(1, System.currentTimeMillis() - startedAt);
                    percent = (int) Math.min(99, read * 100 / total);
                    long eta = Math.max(0, (total - read) * elapsed / read / 1000);
                    message = "解压 " + read * 100 / total + "% · 约剩 " + eta + "s";
                }
            });
            tar.extract(in, assetPath);
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }

        // staging → rootfs，原子替换
        deleteTree(rootfsDir);
        if (!stagingDir.renameTo(rootfsDir)) {
            throw new IOException("把 staging 改名成 rootfs 失败");
        }
        writeString(versionFile, wantedVersion);
        percent = 100;
    }

    private String installedVersion() {
        try {
            if (!versionFile.isFile()) return null;
            return readString(versionFile).trim();
        } catch (Throwable t) {
            return null;
        }
    }

    private JSONObject readManifest() throws Exception {
        InputStream in = app.getAssets().open(MANIFEST);
        try {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) out.write(b, 0, n);
            return new JSONObject(new String(out.toByteArray(), "UTF-8"));
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
    }

    // ───────────────────────── 工具 ─────────────────────────

    private String expand(String s, String nativeLibDir) {
        return s
                .replace("{NATIVE_LIB_DIR}", nativeLibDir)
                .replace("{ROOTFS}", rootfsDir.getAbsolutePath())
                .replace("{TMP}", tmpDir.getAbsolutePath())
                .replace("{FILES_DIR}", app.getFilesDir().getAbsolutePath())
                .replace("{PORT}", String.valueOf(port));
    }

    private static String originOf(String url) {
        int q = url.indexOf('?');
        if (q < 0) q = url.indexOf('#');
        if (q < 0) q = url.length();
        String s = url.substring(0, q);
        // 日志里是 ...:3080/?token=…，结尾那个 / 不能留，否则拼出 //?token=
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    private int pickPort() {
        for (int p = PORT_FIRST; p <= PORT_LAST; p++) {
            ServerSocket s = null;
            try {
                s = new ServerSocket();
                s.setReuseAddress(true);
                s.bind(new InetSocketAddress("127.0.0.1", p));
                return p;
            } catch (Throwable ignored) {
                // 被占，下一个
            } finally {
                if (s != null) try { s.close(); } catch (IOException ignored) { }
            }
        }
        return PORT_FIRST;
    }

    /**
     * 引擎退出后自己拉起来。宿主重启类操作（purge 应用补丁、插件重载）会主动让引擎退出，
     * 之前只标错误不重启，前端就一直卡在「重新连接中」。连续 3 次仍失败则停下来避免死循环。
     */
    private void scheduleAutoRestart(final int code) {
        if (autoRestartPending) return;
        if (crashCount >= 3) {
            appendLog("连续退出 3 次，停止自动重启");
            return;
        }
        crashCount++;
        autoRestartPending = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(4000L); } catch (InterruptedException ignored) { }
                autoRestartPending = false;
                if (S_ERROR.equals(state) || S_RUNNING.equals(state)) {
                    appendLog("引擎退出（code " + code + "）后自动重启，第 " + crashCount + " 次");
                    restart();
                }
            }
        }, "dfz-autorestart");
        t.setDaemon(true);
        t.start();
    }

    private void fail(String msg) {
        state = S_ERROR;
        message = msg == null ? "未知错误" : msg;
        DshWork.detach();
        Log.e(TAG, message);
        appendLog("[error] " + message);
    }

    private static String shortMsg(Throwable t) {
        String m = t.getMessage();
        if (m == null || m.isEmpty()) m = t.getClass().getSimpleName();
        return m.length() > 200 ? m.substring(0, 200) : m;
    }

    private void appendLog(String line) {
        try {
            FileOutputStream out = new FileOutputStream(logFile, true);
            try {
                out.write((line + "\n").getBytes("UTF-8"));
            } finally {
                out.close();
            }
            if (logFile.length() > 512 * 1024) {
                // 只保留后半段
                RandomAccessFile raf = new RandomAccessFile(logFile, "rw");
                try {
                    long keep = 256 * 1024;
                    long start = logFile.length() - keep;
                    byte[] tail = new byte[(int) keep];
                    raf.seek(start);
                    raf.readFully(tail);
                    raf.setLength(0);
                    raf.write(tail);
                } finally {
                    raf.close();
                }
            }
        } catch (Throwable ignored) { }
    }

    public String tailLog(int lines) {
        try {
            RandomAccessFile raf = new RandomAccessFile(logFile, "r");
            try {
                long len = raf.length();
                long start = Math.max(0, len - 16384);
                byte[] b = new byte[(int) (len - start)];
                raf.seek(start);
                raf.readFully(b);
                String all = new String(b, "UTF-8");
                String[] parts = all.split("\n");
                StringBuilder sb = new StringBuilder();
                for (int i = Math.max(0, parts.length - lines); i < parts.length; i++) {
                    sb.append(parts[i]).append('\n');
                }
                return sb.toString();
            } finally {
                raf.close();
            }
        } catch (Throwable t) {
            return "";
        }
    }

    private static String readString(File f) throws IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] b = new byte[(int) Math.min(f.length(), 4096)];
            int n = in.read(b);
            return new String(b, 0, Math.max(0, n), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static void writeString(File f, String s) throws IOException {
        FileOutputStream out = new FileOutputStream(f);
        try { out.write(s.getBytes("UTF-8")); } finally { out.close(); }
    }

    private static void deleteTree(File f) {
        if (f == null) return;
        if (!f.exists() && !java.nio.file.Files.isSymbolicLink(f.toPath())) return;
        File[] kids = f.listFiles();
        if (kids != null) {
            // rootfs 里大量目录是 0555/0444，属主不加写权限就删不掉子项
            //noinspection ResultOfMethodCallIgnored
            f.setWritable(true, true);
            f.setReadable(true, true);
            f.setExecutable(true, true);
            for (File k : kids) deleteTree(k);
        }
        //noinspection ResultOfMethodCallIgnored
        f.setWritable(true, true);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
