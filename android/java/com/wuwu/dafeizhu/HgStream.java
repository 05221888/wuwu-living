package com.wuwu.dafeizhu;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 红果专用的本机播放服务。
 *
 * 为什么必须有它（而不是让网页直接播远程地址）：
 *   红果给的片源是 **CENC 加密的 MP4**（encv + sinf + tenc，逐样本 AES-128-CTR），
 *   浏览器和 VideoView 都放不了。唯一能播的办法是先在本地解密成普通 MP4。
 *   而网页（WebView 里的 JS）拿不到随机写文件的能力，也不适合在 JS 里做
 *   几万次 AES 调用 —— 所以这条链路必须落在原生层：
 *
 *     JS 调 DFZ.hgPrepare(vid)  →  Java 取直链 + 下载 + 解密 + 减壳
 *                               →  落到私有目录的普通 mp4
 *                               →  返回 http://127.0.0.1:PORT/<token>
 *     <video src="..."> 交给这个本机端口，由它带 Range 发给播放器。
 *
 * 为什么还要自建一个 ServerSocket 而不是直接给 file:// ：
 *   VideoView 对 file:// 支持不稳（不同机器 codec 支持差异大），
 *   而且没有 Range 就不能拖动进度。走本机 HTTP 就同时解决这两件事。
 */
final class HgStream {

    /** 一条已准备好的成品：解密后 mp4 的路径 + 显示信息。 */
    static final class Ready {
        final String token;
        final File file;
        final long size;
        final String quality;
        Ready(String token, File file, long size, String quality) {
            this.token = token; this.file = file; this.size = size; this.quality = quality;
        }
    }

    private static final java.util.Map<String, File> FILES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * 「边下边解边播」的成品：文件已经按最终长度建好，但只有前面一段是解密好的。
     * 读取时若碰到还没解到的字节，就在这里等（最多等到超时），
     * 而不是让播放器读到一堆 0 或直接 EOF —— 那正是「第二集播一半黑屏」的来源。
     */
    static final class Feed {
        final File file;
        final long total;
        volatile long readyEnd = 0;       // [0, readyEnd) 已经解密完成，可以直接读
        volatile boolean complete = false;
        volatile String error = null;
        /** 播放器读到这里发现还没解：叫醒原生任务去补下载（预取停在半路时用）。 */
        volatile Runnable onDemand = null;
        private final Object lock = new Object();

        Feed(File file, long total, boolean complete) {
            this.file = file;
            this.total = Math.max(0, total);
            if (complete) { this.readyEnd = this.total; this.complete = true; }
        }

        void markReady(long end) {
            synchronized (lock) {
                if (end > readyEnd) readyEnd = Math.min(total, end);
                lock.notifyAll();
            }
        }

        void markComplete() {
            synchronized (lock) {
                readyEnd = total;
                complete = true;
                lock.notifyAll();
            }
        }

        void fail(String msg) {
            synchronized (lock) {
                error = msg == null ? "下载中断" : msg;
                lock.notifyAll();
            }
        }

        /** 等到 pos 之前的字节都解密好；超时返回 false（调用方关连接，让播放器重连）。 */
        boolean await(long pos, long timeoutMs) {
            long deadline = System.currentTimeMillis() + Math.max(0, timeoutMs);
            synchronized (lock) {
                while (readyEnd <= pos) {
                    if (complete || error != null) return readyEnd > pos;
                    long left = deadline - System.currentTimeMillis();
                    if (left <= 0) return false;
                    try { lock.wait(Math.min(left, 500)); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        return false;
                    }
                }
                return true;
            }
        }

        boolean isComplete() { return complete; }
    }

    private static final java.util.Map<String, Feed> FEEDS = new java.util.concurrent.ConcurrentHashMap<>();

    private static ServerSocket server;
    private static int port = 0;
    // 以前固定 4 条线程：MediaPlayer 换集时会留下几条空闲连接，每条都要在读请求行上
    // 干等到超时，4 条占满后新一集的请求排不上队 —— 表现就是「第二/三集卡住十几秒」。
    // 改成按需扩容、空闲自动回收。
    private static final ExecutorService pool = Executors.newCachedThreadPool();

    private HgStream() {}

    /** 已就绪的成品登记到 token 表，供 HTTP 层按 token 取文件。 */
    /** 最近一条流的真实分辨率（WebView 83 对本地流不报 videoWidth，只能自己从 mp4 里读）。 */
    private static volatile int lastW = 0, lastH = 0;

    private static volatile File lastFile;

    static int[] lastSize() {
        // 登记时文件可能还没写完（moov 在尾部），等网页来问的时候再补读一次
        if (lastW == 0 && lastFile != null) probeSize(lastFile);
        return new int[]{lastW, lastH};
    }

    /** 从 mp4 的 moov/tkhd 里抠出画面宽高，读不到就返回 0。 */
    static void probeSize(File f) {
        lastW = 0; lastH = 0;
        if (f == null || !f.isFile()) return;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            int[] wh = findTkhd(raf, 0, raf.length(), 0);
            if (wh != null && wh[0] > 0 && wh[1] > 0) { lastW = wh[0]; lastH = wh[1]; }
        } catch (Exception ignore) {}
    }

    private static int[] findTkhd(java.io.RandomAccessFile raf, long start, long end, int depth) throws java.io.IOException {
        long p = start;
        byte[] head = new byte[8];
        while (p + 8 <= end) {
            raf.seek(p);
            raf.readFully(head);
            long size = ((long) (head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16) | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
            String type = new String(head, 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            long hdr = 8;
            if (size == 1) {
                byte[] big = new byte[8];
                raf.readFully(big);
                size = 0;
                for (int i = 0; i < 8; i++) size = (size << 8) | (big[i] & 0xFF);
                hdr = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < hdr) return null;
            if ("moov".equals(type) || "trak".equals(type) || "mdia".equals(type)) {
                if ("trak".equals(type)) {
                    int[] wh = tkhdIn(raf, p + hdr, p + size, depth + 1);
                    if (wh != null) return wh;
                } else {
                    int[] wh = findTkhd(raf, p + hdr, p + size, depth + 1);
                    if (wh != null) return wh;
                }
            }
            p += size;
        }
        return null;
    }

    private static int[] tkhdIn(java.io.RandomAccessFile raf, long start, long end, int depth) throws java.io.IOException {
        long p = start;
        byte[] head = new byte[8];
        while (p + 8 <= end) {
            raf.seek(p);
            raf.readFully(head);
            long size = ((long) (head[0] & 0xFF) << 24) | ((head[1] & 0xFF) << 16) | ((head[2] & 0xFF) << 8) | (head[3] & 0xFF);
            String type = new String(head, 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
            long hdr = 8;
            if (size == 1) {
                byte[] big = new byte[8];
                raf.readFully(big);
                size = 0;
                for (int i = 0; i < 8; i++) size = (size << 8) | (big[i] & 0xFF);
                hdr = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < hdr) return null;
            if ("tkhd".equals(type)) {
                long len = size - hdr;
                if (len < 84) return null;
                raf.seek(p + hdr);
                int ver = raf.readUnsignedByte();
                int off = (ver == 1) ? 96 : 84;
                if (off > len) return null;
                raf.seek(p + hdr + off - 8);
                int w = raf.readInt() >>> 16;
                int h = raf.readInt() >>> 16;
                if (w > 0 && h > 0) return new int[]{w, h};
                return null;
            }
            if ("edts".equals(type) || "mdia".equals(type)) {
                int[] wh = tkhdIn(raf, p + hdr, p + size, depth + 1);
                if (wh != null) return wh;
            }
            p += size;
        }
        return null;
    }

    static Ready register(File file, String quality) {
        String token = Long.toHexString(System.nanoTime()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
        FILES.put(token, file);
        FEEDS.put(token, new Feed(file, file.length(), true));
        lastFile = file;
        try { probeSize(file); } catch (Exception ignore) {}
        return new Ready(token, file, file.length(), quality == null ? "" : quality);
    }

    /**
     * 登记一条「还在长」的流：长度按最终值算，读取时按 Feed.readyEnd 等数据。
     * 必须在文件已经 setLength(total)、且首段已解密后调用。
     */
    static Ready registerGrowing(File file, long total, String quality) {
        String token = Long.toHexString(System.nanoTime()) + Integer.toHexString((int) (Math.random() * 0xFFFF));
        Feed feed = new Feed(file, total, false);
        FILES.put(token, file);
        FEEDS.put(token, feed);
        lastFile = file;
        try { probeSize(file); } catch (Exception ignore) {}
        return new Ready(token, file, total, quality == null ? "" : quality);
    }

    static Feed feedOf(String token) { return token == null ? null : FEEDS.get(token); }

    static Feed feedForUrl(String url) {
        String tok = tokenOf(url);
        return tok == null ? null : FEEDS.get(tok);
    }

    /** 这个本机地址背后是不是已经完整落地（完整才能直接 file:// 播）。 */
    static boolean isComplete(String url) {
        Feed f = feedForUrl(url);
        return f != null && f.complete;
    }

    private static String tokenOf(String url) {
        if (url == null) return null;
        try {
            int i = url.indexOf("127.0.0.1");
            if (i < 0) return null;
            int slash = url.indexOf('/', i + 9);
            if (slash < 0) return null;
            String tok = url.substring(slash + 1);
            int q = tok.indexOf('?');
            if (q >= 0) tok = tok.substring(0, q);
            return tok;
        } catch (Throwable e) { return null; }
    }

    static File fileOf(String token) { return FILES.get(token); }

    /**
     * 从本机播放地址反查解密好的文件。播放器优先直接放文件，走 http 那条路
     * 会让系统解析器用「流式」分支，小米 Android 10 的 libmmparser 在这条分支上
     * 解析带 colr 的 mp4 会直接 SIGSEGV（media.extractor 死掉，播放器白屏且不回错）。
     */
    static File fileForUrl(String url) {
        String tok = tokenOf(url);
        if (tok == null) return null;
        File f = FILES.get(tok);
        Feed feed = FEEDS.get(tok);
        // 还在边下边解的流不能给 file://：播放器会读到文件尾部还没写的 0，
        // 必须走本机 HTTP，由 Feed.await 等数据。
        if (feed != null && !feed.complete) return null;
        return (f != null && f.exists()) ? f : null;
    }

    /* 播放器正在播 / 已经排队等着播的片子，钉住不让缓存淘汰删。
       删掉的后果不是「重新取一下」而是本机服务 404，MediaPlayer 会卡在那儿
       十几秒不动 —— 这就是「第二集容易卡住」的真因。 */
    private static final java.util.Set<String> PIN = java.util.concurrent.ConcurrentHashMap.newKeySet();

    static void pin(java.util.Collection<String> urls) {
        java.util.Set<String> keep = java.util.concurrent.ConcurrentHashMap.newKeySet();
        if (urls != null) {
            for (String u : urls) {
                if (u == null || u.isEmpty()) continue;
                int k = u.lastIndexOf('/');
                String tok = k >= 0 ? u.substring(k + 1) : u;
                int q = tok.indexOf('?');
                if (q >= 0) tok = tok.substring(0, q);
                File f = FILES.get(tok);
                if (f != null) keep.add(f.getAbsolutePath());
            }
        }
        PIN.clear();
        PIN.addAll(keep);
    }

    static boolean pinned(File f) { return f != null && PIN.contains(f.getAbsolutePath()); }

    /** 文件已经删了：把 FILES/FEEDS/PIN 里的残留一起清掉，别让地址还指向空文件。 */
    static void forget(File f) {
        if (f == null) return;
        String path = f.getAbsolutePath();
        java.util.Iterator<java.util.Map.Entry<String, File>> it = FILES.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, File> e = it.next();
            if (path.equals(e.getValue().getAbsolutePath())) {
                FEEDS.remove(e.getKey());
                it.remove();
            }
        }
        PIN.remove(path);
    }

    /** 起本机监听（幂等）。只绑 127.0.0.1，外网碰不到。 */
    static synchronized int ensure(Context ctx) throws IOException {
        if (server != null && !server.isClosed()) return port;
        ServerSocket ss = new ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"));
        server = ss;
        port = ss.getLocalPort();
        Thread t = new Thread(() -> {
            while (true) {
                try {
                    final Socket s = ss.accept();
                    pool.execute(() -> serve(s));
                } catch (IOException e) {
                    if (ss.isClosed()) return;
                }
            }
        }, "hg-stream");
        t.setDaemon(true);
        t.start();
        return port;
    }

    /** 最小 HTTP 实现：只做 GET/HEAD + Range，够 VideoView 用。 */
    private static void serve(Socket s) {
        try {
            s.setSoTimeout(4000);   // 真客户端立刻就把请求发过来，空闲连接别占着线程
            java.io.BufferedReader in = new java.io.BufferedReader(
                    new java.io.InputStreamReader(s.getInputStream(), "ISO-8859-1"));
            String line = in.readLine();
            if (line == null) { s.close(); return; }
            String[] first = line.split(" ");
            String method = first.length > 0 ? first[0] : "GET";
            String path = first.length > 1 ? first[1] : "/";
            String range = null;
            String h;
            while ((h = in.readLine()) != null) {
                if (h.isEmpty()) break;
                int c = h.indexOf(':');
                if (c > 0 && h.substring(0, c).trim().equalsIgnoreCase("range")) {
                    range = h.substring(c + 1).trim();
                }
            }

            // 预检请求：带 Range 的跨源 fetch 会先发 OPTIONS
            if ("OPTIONS".equalsIgnoreCase(method)) {
                String pre = "HTTP/1.1 204 No Content\r\n"
                        + "Access-Control-Allow-Origin: *\r\n"
                        + "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n"
                        + "Access-Control-Allow-Headers: Range, Content-Type\r\n"
                        + "Access-Control-Max-Age: 86400\r\n"
                        + "Content-Length: 0\r\nConnection: close\r\n\r\n";
                OutputStream o0 = s.getOutputStream();
                o0.write(pre.getBytes("ISO-8859-1"));
                o0.flush();
                s.close();
                return;
            }

            String token = path.startsWith("/") ? path.substring(1) : path;
            int q = token.indexOf('?');
            if (q >= 0) token = token.substring(0, q);
            File f = FILES.get(token);
            Feed feed = FEEDS.get(token);
            android.util.Log.d("DFZSTREAM", "req " + method + " " + token + " range=" + range
                    + " found=" + (f != null && f.exists()) + " size=" + (f == null ? -1 : f.length()));

            OutputStream out = s.getOutputStream();
            if (f == null || !f.exists()) {
                byte[] body = "404".getBytes("UTF-8");
                out.write(("HTTP/1.1 404 Not Found\r\nContent-Length: " + body.length
                        + "\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
                        .getBytes("ISO-8859-1"));
                out.write(body);
                out.flush();
                s.close();
                return;
            }

            long total = feed != null ? feed.total : f.length();
            long start = 0, end = total - 1;
            boolean partial = false;
            if (range != null && range.startsWith("bytes=")) {
                String spec = range.substring(6).trim();
                int dash = spec.indexOf('-');
                if (dash >= 0) {
                    try {
                        String a = spec.substring(0, dash).trim();
                        String b = spec.substring(dash + 1).trim();
                        if (!a.isEmpty()) start = Long.parseLong(a);
                        if (!b.isEmpty()) end = Long.parseLong(b);
                        if (end >= total) end = total - 1;
                        if (start < 0 || start > end) { start = 0; end = total - 1; }
                        else partial = true;
                    } catch (NumberFormatException ignored) { }
                }
            }
            // 还没解到的位置：等一会儿（最多 20 秒）。等不到就回 503 让播放器重连，
            // 绝不把 0 字节或半截文件喂给它。
            if (!"HEAD".equalsIgnoreCase(method) && feed != null && start < total) {
                if (feed.readyEnd <= start && feed.onDemand != null) {
                    try { feed.onDemand.run(); } catch (Throwable ignored) { }
                }
                if (!feed.await(start, 20000)) {
                    byte[] body = "wait".getBytes("UTF-8");
                    out.write(("HTTP/1.1 503 Service Unavailable\r\nContent-Length: " + body.length
                            + "\r\nRetry-After: 1\r\nAccess-Control-Allow-Origin: *\r\nConnection: close\r\n\r\n")
                            .getBytes("ISO-8859-1"));
                    out.write(body);
                    out.flush();
                    s.close();
                    return;
                }
            }
            long len = Math.max(0, end - start + 1);
            StringBuilder head = new StringBuilder();
            head.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
            head.append("Content-Type: video/mp4\r\n");
            head.append("Accept-Ranges: bytes\r\n");
            // ★ CORS 必须给全：页面来自 https://app.local，播放地址是 http://127.0.0.1:PORT，
            //   属跨源请求。缺这三个头时 WebView 会在 fetch/probe 阶段就拦掉，
            //   控制台报 "blocked by CORS policy"，而原生层其实已经把片子解好了
            //   （日志里 hgPrepare ok）—— 表现为「解密成功但界面说所有源都不可用」。
            //   video 标签本身不受 CORS 限制，但项目里的 probe() 用 fetch 探容器，
            //   所以这一个头是链路能不能走通的必要条件。
            head.append("Access-Control-Allow-Origin: *\r\n");
            head.append("Access-Control-Allow-Headers: Range, Content-Type\r\n");
            head.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges\r\n");
            head.append("Content-Length: ").append(len).append("\r\n");
            if (partial) {
                head.append("Content-Range: bytes ").append(start).append('-').append(end)
                    .append('/').append(total).append("\r\n");
            }
            head.append("Connection: close\r\n\r\n");
            out.write(head.toString().getBytes("ISO-8859-1"));
            out.flush();

            if (!"HEAD".equalsIgnoreCase(method)) {
                FileInputStream fis = new FileInputStream(f);
                try {
                    long skip = start;
                    while (skip > 0) {
                        long n = fis.skip(skip);
                        if (n <= 0) break;
                        skip -= n;
                    }
                    byte[] buf = new byte[65536];
                    long left = len;
                    while (left > 0) {
                        // 正在长的文件：这一块还没解出来就等，等到再发。
                        // ★ 要等到「这一块的最后一个字节」ready，而不是只等开头：
                        //   否则最后 64KB 会伸进还没解密的区域，播放器读到 0，
                        //   表现就是 Invalid NAL length / 花屏。
                        if (feed != null) {
                            long pos = start + (len - left);
                            int want = (int) Math.min(buf.length, left);
                            long need = pos + want - 1;
                            if (feed.readyEnd <= need && feed.onDemand != null) {
                                try { feed.onDemand.run(); } catch (Throwable ignored) { }
                            }
                            if (!feed.await(need, 20000)) break;
                        }
                        int want = (int) Math.min(buf.length, left);
                        int n = fis.read(buf, 0, want);
                        if (n <= 0) break;
                        out.write(buf, 0, n);
                        left -= n;
                    }
                    out.flush();
                } finally {
                    fis.close();
                }
            }
            s.close();
        } catch (Exception e) {
            android.util.Log.d("DFZSTREAM", "err " + e);
            try { s.close(); } catch (IOException ignored) { }
        }
    }
}
