package com.wuwu.dafeizhu;

import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 本地反向代理：WebView 只跟 127.0.0.1:{proxyPort} 说话，代理统一注入 dsh 的 session cookie。
 * <p>
 * 为什么要它：dsh 的 Set-Cookie 是 HttpOnly + SameSite=Strict，而页面从 app.local 跨站跳到
 * 127.0.0.1。这台设备是 WebView 83，实测 CookieManager.setCookie() 能存进去（getCookie 读得到）
 * 但导航请求就是不带，页面永远 401。把 cookie 挪到服务端注入最省事，顺便以后要做响应层
 * JS 降级也有个统一落点。
 * <p>
 * 实现上刻意简单：每个请求一条上游连接、响应写完就关（本地回环，开销可以忽略），
 * 支持 Content-Length / chunked / 读到 EOF 三种响应体，SSE 这种长连接靠 EOF 自然流式透传。
 */
public class LocalProxy {

    private static final String TAG = "dafeizhu-proxy";
    private static final int MAX_HEAD = 64 * 1024;

    private final int targetPort;
    private String polyfill;
    private final String targetHost = "127.0.0.1";
    private ServerSocket server;
    private volatile boolean running;
    private volatile String cookie;
    private volatile String extraHeaders;

    public LocalProxy(int targetPort) {
        this.targetPort = targetPort;
    }

    /** 注入到 HTML &#60;head&#62; 里的兼容脚本（assets/dsh/polyfill.js）。 */
    public void setPolyfill(String js) {
        this.polyfill = js;
    }

    /** 形如 "dsh-auth-xxx=v1.…"，null 表示不带。 */
    public void setCookie(String c) {
        this.cookie = c;
    }

    /** 额外要注入的请求头（每行一条，\r\n 分隔），可为 null。 */
    public void setExtraHeaders(String h) {
        this.extraHeaders = h;
    }

    public int start() throws IOException {
        server = new ServerSocket(0, 64, InetAddress.getByName("127.0.0.1"));
        running = true;
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        Thread w = new Thread(new Runnable() {
                            @Override public void run() { session(s); }
                        }, "proxy-conn");
                        w.setDaemon(true);
                        w.start();
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "proxy-accept");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "listen 127.0.0.1:" + server.getLocalPort() + " -> " + targetPort);
        return server.getLocalPort();
    }

    public void stop() {
        running = false;
        try { if (server != null) server.close(); } catch (IOException ignored) { }
        server = null;
    }

    // ───────────────────────── 单连接 ─────────────────────────

    private void session(Socket client) {
        Socket up = null;
        try {
            client.setTcpNoDelay(true);
            InputStream cin = client.getInputStream();
            OutputStream cout = client.getOutputStream();

            byte[] head = readHead(cin);
            if (head == null) return;

            String headText = new String(head, "UTF-8");
            String[] lines = headText.split("\r\n");
            if (lines.length == 0 || lines[0].isEmpty()) return;

            String requestLine = lines[0];
            Log.i(TAG, ">> " + requestLine);
            int contentLength = 0;
            boolean expect100 = false;
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i];
                int c = ln.indexOf(':');
                if (c <= 0) continue;
                String k = ln.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String v = ln.substring(c + 1).trim();
                if ("content-length".equals(k)) {
                    try { contentLength = Integer.parseInt(v); } catch (NumberFormatException ignored) { }
                } else if ("expect".equals(k) && v.toLowerCase(Locale.ROOT).contains("100-continue")) {
                    expect100 = true;
                }
            }

            byte[] body = new byte[0];
            if (contentLength > 0) {
                body = new byte[contentLength];
                int off = 0;
                while (off < contentLength) {
                    int n = cin.read(body, off, contentLength - off);
                    if (n < 0) break;
                    off += n;
                }
                if (off != contentLength) {
                    byte[] cut = new byte[off];
                    System.arraycopy(body, 0, cut, 0, off);
                    body = cut;
                }
            }

            // 扫一遍：是不是 WebSocket 升级，以及浏览器的 Origin 是什么
            boolean isWs = false;
            String originHdr = null;
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i];
                int c = ln.indexOf(':');
                if (c <= 0) continue;
                String k = ln.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String v = ln.substring(c + 1).trim();
                if ("upgrade".equals(k) && v.toLowerCase(Locale.ROOT).contains("websocket")) isWs = true;
                if ("origin".equals(k)) originHdr = v;
            }

            if (requestLine.contains("/api/") || isWs) {
                String sfs = null, ref = null, hostH = null;
                for (int i = 1; i < lines.length; i++) {
                    String ln = lines[i];
                    int c = ln.indexOf(':');
                    if (c <= 0) continue;
                    String k = ln.substring(0, c).trim().toLowerCase(Locale.ROOT);
                    String v = ln.substring(c + 1).trim();
                    if ("sec-fetch-site".equals(k)) sfs = v;
                    else if ("referer".equals(k)) ref = v;
                    else if ("host".equals(k)) hostH = v;
                }
                Log.i(TAG, "req " + requestLine + " host=" + hostH + " origin=" + originHdr
                        + " sfs=" + sfs + " referer=" + ref);
            }

            // 组上游请求头
            StringBuilder sb = new StringBuilder();
            sb.append(requestLine).append("\r\n");
            for (int i = 1; i < lines.length; i++) {
                String ln = lines[i];
                int c = ln.indexOf(':');
                if (c <= 0) continue;
                String k = ln.substring(0, c).trim().toLowerCase(Locale.ROOT);
                if ("host".equals(k) || "connection".equals(k) || "cookie".equals(k)
                        || "origin".equals(k)
                        || "proxy-connection".equals(k) || "keep-alive".equals(k)
                        || "accept-encoding".equals(k)) {
                    continue;
                }
                // 不协商 permessage-deflate：两端压缩参数不一致时 ws 帧会解不开，
                // 上游 ws 直接 terminate。裸帧透传最省心（本地回环也不差这点带宽）。
                if ("sec-websocket-extensions".equals(k)) continue;
                sb.append(ln).append("\r\n");
            }
            sb.append("Host: ").append(targetHost).append(':').append(targetPort).append("\r\n");
            if (isWs) {
                sb.append("Connection: Upgrade\r\n");
            } else {
                sb.append("Connection: close\r\n");
                // 别让上游压缩：本地回环带宽不值钱，省得还要解压
                sb.append("Accept-Encoding: identity\r\n");
            }
            // dsh 的 route-guard 会比对 Origin；浏览器发的是代理端口，必须改回上游端口
            if (originHdr != null) {
                sb.append("Origin: http://").append(targetHost).append(':').append(targetPort).append("\r\n");
            }
            String ck = cookie;
            if (ck != null && !ck.isEmpty()) sb.append("Cookie: ").append(ck).append("\r\n");
            String extra = extraHeaders;
            if (extra != null && !extra.isEmpty()) sb.append(extra).append("\r\n");
            sb.append("\r\n");

            up = new Socket(targetHost, targetPort);
            up.setTcpNoDelay(true);
            OutputStream uout = up.getOutputStream();

            if (expect100) {
                // 直接连体发，同时回一句 100，别让客户端干等
                cout.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes("UTF-8"));
                cout.flush();
            }

            uout.write(sb.toString().getBytes("UTF-8"));
            if (body.length > 0) uout.write(body);
            uout.flush();

            InputStream uin = up.getInputStream();
            byte[] respHead = readHead(uin);
            if (respHead == null) {
                writeSimple(cout, 502, "upstream closed");
                return;
            }

            // WebSocket：握手成功后这条连接就变成裸字节管道，不再按 HTTP 解析
            if (isWs) {
                String hs = new String(respHead, "UTF-8");
                String first = hs.split("\r\n")[0];
                if (first.contains(" 101")) {
                    String clean = hs.replaceAll("(?i)Sec-WebSocket-Extensions:[^\r\n]*\r\n", "");
                    cout.write(clean.getBytes("UTF-8"));
                    cout.flush();
                    final InputStream wsIn1 = uin, wsIn2 = cin;
                    final OutputStream wsOut1 = cout, wsOut2 = uout;
                    final long[] cnt = new long[2];
                    Thread up2down = new Thread(new Runnable() {
                        @Override public void run() {
                            try { cnt[0] = copyToEofCount(wsIn1, wsOut1); }
                            catch (Throwable t) { Log.w(TAG, "ws-down err " + t); }
                        }
                    }, "ws-down");
                    Thread down2up = new Thread(new Runnable() {
                        @Override public void run() {
                            try { cnt[1] = copyToEofCount(wsIn2, wsOut2); }
                            catch (Throwable t) { Log.w(TAG, "ws-up err " + t); }
                        }
                    }, "ws-up");
                    up2down.setDaemon(true);
                    down2up.setDaemon(true);
                    up2down.start();
                    down2up.start();
                    Log.i(TAG, "ws open :: " + hs.replace("\r\n", " | "));
                    try { up2down.join(); } catch (InterruptedException ignored) { }
                    Log.i(TAG, "ws closed down=" + cnt[0] + " up=" + cnt[1]);
                    return;
                }
                Log.w(TAG, "ws rejected " + first);
            }

            String respText = new String(respHead, "UTF-8");
            String[] rlines = respText.split("\r\n");
            String statusLine = rlines.length > 0 ? rlines[0] : "HTTP/1.1 502 Bad Gateway";
            int status = 200;
            try {
                String[] parts = statusLine.split(" ");
                if (parts.length > 1) status = Integer.parseInt(parts[1]);
            } catch (Throwable ignored) { }

            long respLen = -1;
            boolean chunked = false;
            String contentType = null;
            String contentEncoding = null;
            List<String> outHeaders = new ArrayList<String>();
            for (int i = 1; i < rlines.length; i++) {
                String ln = rlines[i];
                int c = ln.indexOf(':');
                if (c <= 0) continue;
                String k = ln.substring(0, c).trim().toLowerCase(Locale.ROOT);
                String v = ln.substring(c + 1).trim();
                if ("transfer-encoding".equals(k)) {
                    if (v.toLowerCase(Locale.ROOT).contains("chunked")) chunked = true;
                    continue;
                }
                if ("connection".equals(k) || "keep-alive".equals(k)) continue;
                if ("content-length".equals(k)) {
                    try { respLen = Long.parseLong(v); } catch (NumberFormatException ignored) { }
                    continue;
                }
                if ("content-type".equals(k)) contentType = v;
                if ("content-encoding".equals(k)) contentEncoding = v;
                outHeaders.add(ln);
            }

            String ctLower = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
            boolean isHtml = ctLower.startsWith("text/html");
            boolean isSse = ctLower.startsWith("text/event-stream");
            boolean clean = contentEncoding == null || contentEncoding.isEmpty();

            // chunked 一律先解包成定长再返回：一是能对 HTML 做注入，二是把 chunk 头透传出去
            // 却没带 Transfer-Encoding 会让浏览器把 "af29" 当成正文（踩过）。
            // 只有 HTML 需要缓冲（要在 charset 之后插 polyfill）。
            // 其余一律流式透传：dsh 的 connection / 事件通道是长连接流，缓冲住就永远等不到 ready。
            byte[] bodyBuf = null;
            if (isHtml && clean && status == 200 && polyfill != null && polyfill.length() > 0) {
                if (chunked) {
                    bodyBuf = readChunked(uin);
                } else if (respLen >= 0 && respLen <= 8L * 1024 * 1024) {
                    ByteArrayOutputStream bo = new ByteArrayOutputStream((int) respLen);
                    copyFixed(uin, bo, respLen);
                    bodyBuf = bo.toByteArray();
                }
                if (bodyBuf != null) {
                    int before = bodyBuf.length;
                    bodyBuf = injectHtml(bodyBuf);
                    Log.i(TAG, "html injected " + before + " -> " + bodyBuf.length);
                }
            }

            StringBuilder rh = new StringBuilder();
            rh.append(statusLine).append("\r\n");
            for (String h : outHeaders) rh.append(h).append("\r\n");
            if (bodyBuf != null) {
                rh.append("Content-Length: ").append(bodyBuf.length).append("\r\n");
            } else if (chunked) {
                rh.append("Transfer-Encoding: chunked\r\n");
            } else if (respLen >= 0) {
                rh.append("Content-Length: ").append(respLen).append("\r\n");
            }
            rh.append("Connection: close\r\n\r\n");
            cout.write(rh.toString().getBytes("UTF-8"));
            cout.flush();

            if (bodyBuf != null) {
                cout.write(bodyBuf);
            } else if (status == 204 || status == 304 || (status >= 100 && status < 200)) {
                // 无 body
            } else if (chunked) {
                long n0 = System.currentTimeMillis();
                copyChunked(uin, cout);
                Log.i(TAG, "<< chunked done in " + (System.currentTimeMillis() - n0) + "ms " + requestLine);
            } else if (respLen >= 0) {
                copyFixed(uin, cout, respLen);
            } else {
                copyToEof(uin, cout);
            }
            cout.flush();
        } catch (Throwable t) {
            Log.w(TAG, "session: " + t);
        } finally {
            if (up != null) try { up.close(); } catch (IOException ignored) { }
            try { client.close(); } catch (IOException ignored) { }
        }
    }

    // ───────────────────────── 工具 ─────────────────────────

    /** 去掉 rootfs 里那份内联 polyfill（它插在 charset 声明之前，老 WebView 会按 latin-1 解），
     *  再在 &#60;meta charset&#62; 之后插一份带错误上报的。 */
    private byte[] injectHtml(byte[] raw) {
        String html = new String(raw, java.nio.charset.StandardCharsets.UTF_8);
        html = html.replaceAll("(?s)<script>\\s*/\\* dfz-polyfill.*?</script>", "");
        // HTML 里的内联 boot 脚本也有 ??= （Chrome 85+），dsh 升级后可能变，按模式统一展开
        html = html.replaceAll("([A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*)\\s*\\?\\?=\\s*", "$1 = $1 ?? ");
        html = html.replaceAll("([A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*)\\s*\\|\\|=\\s*", "$1 = $1 || ");
        html = html.replaceAll("([A-Za-z_$][A-Za-z0-9_$]*(?:\\.[A-Za-z_$][A-Za-z0-9_$]*)*)\\s*&&=\\s*", "$1 = $1 && ");
        String block = "<script>" + polyfill + "</script>";
        int m = html.indexOf("<meta charset=");
        if (m >= 0) {
            int close = html.indexOf('>', m);
            if (close > 0) html = html.substring(0, close + 1) + block + html.substring(close + 1);
        } else {
            int h = html.indexOf("<head>");
            if (h >= 0) html = html.substring(0, h + 6) + block + html.substring(h + 6);
        }
        return html.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(1024);
        // 0=普通, 1=刚见 \r, 2=已见 \r\n, 3=已见 \r\n\r
        int state = 0;
        while (bo.size() < MAX_HEAD) {
            int b = in.read();
            if (b < 0) return bo.size() == 0 ? null : bo.toByteArray();
            bo.write(b);
            if (b == '\r') {
                state = (state == 2) ? 3 : 1;
            } else if (b == '\n') {
                if (state == 1) state = 2;
                else if (state == 3) return bo.toByteArray();
                else state = 0;
            } else {
                state = 0;
            }
        }
        return bo.toByteArray();
    }

    private static void copyFixed(InputStream in, OutputStream out, long len) throws IOException {
        byte[] buf = new byte[16 * 1024];
        long left = len;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) break;
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static long copyToEofCount(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16 * 1024];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
            total += n;
        }
        return total;
    }

    private static void copyToEof(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16 * 1024];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
            out.flush();
        }
    }

    /** 原样透传 chunked 编码。 */
    private static void copyChunked(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16 * 1024];
        while (true) {
            String line = readLine(in);
            if (line == null) return;
            out.write((line + "\r\n").getBytes("UTF-8"));
            int size;
            try {
                String s = line;
                int sem = s.indexOf(';');
                if (sem > 0) s = s.substring(0, sem);
                size = Integer.parseInt(s.trim(), 16);
            } catch (NumberFormatException e) {
                return;
            }
            if (size == 0) {
                // 尾巴：trailer + 空行
                String t;
                while ((t = readLine(in)) != null) {
                    out.write((t + "\r\n").getBytes("UTF-8"));
                    if (t.isEmpty()) break;
                }
                return;
            }
            int left = size;
            while (left > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, left));
                if (n < 0) return;
                out.write(buf, 0, n);
                left -= n;
            }
            // 上游每个 chunk 数据后面还有一组 CRLF，必须吃掉，否则下一轮 readLine
            // 读到的是空行、size 解析失败，浏览器就报 ERR_INVALID_CHUNKED_ENCODING
            readLine(in);
            out.write('\r');
            out.write('\n');
        }
    }

    private static byte[] readChunked(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(8192);
        byte[] buf = new byte[16 * 1024];
        while (true) {
            String line = readLine(in);
            if (line == null) break;
            int size;
            try {
                String s = line;
                int sem = s.indexOf(';');
                if (sem > 0) s = s.substring(0, sem);
                size = Integer.parseInt(s.trim(), 16);
            } catch (NumberFormatException e) {
                break;
            }
            if (size == 0) {
                String t;
                while ((t = readLine(in)) != null && !t.isEmpty()) { /* trailer */ }
                break;
            }
            int left = size;
            while (left > 0) {
                int n = in.read(buf, 0, Math.min(buf.length, left));
                if (n < 0) return bo.toByteArray();
                bo.write(buf, 0, n);
                left -= n;
            }
            readLine(in); // CRLF
        }
        return bo.toByteArray();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream(64);
        int b;
        while ((b = in.read()) >= 0) {
            if (b == '\n') {
                String s = new String(bo.toByteArray(), "UTF-8");
                if (s.endsWith("\r")) s = s.substring(0, s.length() - 1);
                return s;
            }
            bo.write(b);
            if (bo.size() > 8192) break;
        }
        return bo.size() == 0 ? null : new String(bo.toByteArray(), "UTF-8");
    }

    private static void writeSimple(OutputStream out, int code, String msg) {
        try {
            String body = msg;
            String s = "HTTP/1.1 " + code + " " + msg + "\r\nContent-Type: text/plain; charset=utf-8\r\n"
                    + "Content-Length: " + body.getBytes("UTF-8").length + "\r\nConnection: close\r\n\r\n" + body;
            out.write(s.getBytes("UTF-8"));
            out.flush();
        } catch (IOException ignored) { }
    }
}
