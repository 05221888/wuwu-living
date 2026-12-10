package com.wuwu.dafeizhu;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;

/**
 * 边下边解边播。
 *
 * 红果这批片源的 moov 就在文件最前面（ftyp / moov / free / mdat），
 * 所以完全不需要等整集下完：
 *   ① 先拿文件头 + moov（几百 KB），解析样本表；
 *   ② 开一个「收尾线程」从 0 往后按样本顺序解密，解到哪、readyEnd 就推到哪；
 *   ③ 本机 HTTP（HgStream）按 readyEnd 供给，播放器读到没解好的位置会等，
 *      而不是读到 0 或 EOF。
 *
 * 这样起播点从「整集下载 + 整集解密完成」（原来 10~25 秒）提前到
 * 「头 1MB 解密完成」（通常 1 秒内），后面的下载和播放同时进行。
 */
final class HgProgressive {

    interface Listener {
        void onPlayable(Job job, String playUrl, long total, long ms);
        void onComplete(Job job, String playUrl, long total, long ms);
        void onFailed(Job job, String playUrl, String msg, boolean afterPlayable);
    }

    /** moov 都没在前 512KB 里：这种片源退回老的「整集下载后解密」路径。 */
    static final class NotFastStart extends Exception {
        NotFastStart(String m) { super(m); }
    }

    private static final int BLOCK = 64 * 1024;
    private static final int MOOV_PROBE = 512 * 1024;
    private static final int PREFIX = 2 * 1024 * 1024;
    private static final int PLAYABLE_BYTES = 1024 * 1024;
    private static final int TAIL_PARTS = 6;

    static final class Sample {
        long off;
        int size;
        HgDecrypt.Track track;
        int index;
    }

    /** 预取停在半路：不是失败，只是把下载位让给前台。 */
    static final class ParkedException extends Exception {
        ParkedException() { super("parked"); }
    }

    private static final int PARK_EXTRA = 2 * 1024 * 1024;

    static final class Job {
        final String key;
        final String url;
        final String ua;
        final String referer;
        final File file;
        final long total;
        final long startedAt;
        final Listener listener;
        final String playUrl;
        final HgStream.Feed feed;
        volatile boolean foreground;
        private boolean headerReady = false;
        /** 预取任务只下到「够播 + 2MB」就先松手，别把后面前台那一集堵在门口。 */
        private volatile boolean parked = false;
        /** 被新前台任务顶掉：不管前后台，立刻停止下载；已解出的部分仍可播。 */
        private volatile boolean stopNow = false;
        private final AtomicBoolean resuming = new AtomicBoolean(false);
        private volatile HttpURLConnection activeConn = null;

        private final boolean[] blocks;
        private final Object fileLock = new Object();
        private final Object blockLock = new Object();
        private final AtomicBoolean reported = new AtomicBoolean(false);
        private final AtomicBoolean complete = new AtomicBoolean(false);
        private final AtomicBoolean dead = new AtomicBoolean(false);
        private volatile String error = null;
        /** 这一集换走/看完后，下完就删，不留在缓存里。 */
        private volatile boolean dropAfter = false;

        private List<Sample> samples = new ArrayList<>();
        private long firstSampleOff = 0;
        private long playableAt = 0;
        private HgDecrypt.View moovView;
        private HgDecrypt.Box moovBox;
        private Cipher cipher;
        private SecretKeySpec keySpec;
        private byte[] aesKey;
        private long lastProgressLog = 0;
        private RandomAccessFile finRaf;

        Job(String key, String url, String ua, String referer, File file, long total,
            boolean foreground, Listener listener, String playUrl, HgStream.Feed feed) {
            this.key = key;
            this.url = url;
            this.ua = ua;
            this.referer = referer;
            this.file = file;
            this.total = total;
            this.foreground = foreground;
            this.listener = listener;
            this.playUrl = playUrl;
            this.feed = feed;
            this.startedAt = System.currentTimeMillis();
            int n = (int) ((total + BLOCK - 1) / BLOCK);
            this.blocks = new boolean[Math.max(1, n)];
        }

        long readyEnd() { return feed.readyEnd; }
        boolean playable() { return reported.get(); }
        boolean failed() { return error != null && dead.get(); }
        String error() { return error; }
        boolean isComplete() { return complete.get(); }
        boolean isForeground() { return foreground; }
        boolean isParked() { return parked; }
        boolean dropAfter() { return dropAfter; }

        void dropWhenDone() {
            dropAfter = true;
            // 已经下完的：不用等回调，马上删
            if (complete.get()) HgApi.dropFile(file);
        }

        /** 换走时还没下完：直接停掉、删半截，别等它慢慢下完再删。 */
        void dropNow() {
            dropAfter = true;
            dead.set(true);
            stopNow = true;
            park();
            try { if (finRaf != null) finRaf.close(); } catch (Throwable ignored) { }
            HgApi.dropFile(file);
            feed.fail("已换集，临时文件已删");
        }

        /** 前台任务插队时，后台任务先停手；还没用到，留给后续调度。 */
        void abort() {
            dead.set(true);
            feed.fail("用户换集，后台任务暂停");
        }

        private void markBlock(int i) {
            synchronized (blockLock) {
                if (i >= 0 && i < blocks.length) blocks[i] = true;
                blockLock.notifyAll();
            }
        }

        private boolean hasBlock(int i) {
            synchronized (blockLock) {
                return i >= 0 && i < blocks.length && blocks[i];
            }
        }

        private boolean hasRange(long from, long to) {
            if (to <= from) return true;
            int a = (int) (from / BLOCK);
            int b = (int) ((to + BLOCK - 1) / BLOCK);
            synchronized (blockLock) {
                for (int i = a; i < b && i < blocks.length; i++) if (!blocks[i]) return false;
                return true;
            }
        }

        private void awaitRange(long from, long to, long timeoutMs) throws Exception {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (!hasRange(from, to)) {
                if (dead.get()) throw new Exception(error == null ? "已取消" : error);
                if (parked) {
                    // 预取/被顶掉停在半路：等用户真要看时 resume() 再继续，不算失败
                    deadline = System.currentTimeMillis() + timeoutMs;
                    synchronized (blockLock) { blockLock.wait(80); }
                    continue;
                }
                if (System.currentTimeMillis() > deadline) {
                    throw new Exception("等下载超时 " + from + "-" + to);
                }
                synchronized (blockLock) {
                    blockLock.wait(30);
                }
            }
        }

        private void markReady(long end) {
            feed.markReady(end);
            long now = System.currentTimeMillis();
            if (now - lastProgressLog >= 800) {
                lastProgressLog = now;
                Log.d("DFZPLAY", "stream ready " + (feed.readyEnd / 1024) + "/" + (total / 1024) + "KB");
            }
            if (!reported.get() && feed.readyEnd >= playableAt) {
                if (reported.compareAndSet(false, true)) {
                    listener.onPlayable(this, playUrl, total, now - startedAt);
                }
            }
            if (shouldPark()) park();
        }

        private void fail(String msg, boolean afterPlayable) {
            if (dead.get() && error != null) return;
            dead.set(true);
            error = msg == null ? "片源中断" : msg;
            feed.fail(error);
            Log.w("DFZPLAY", "stream fail " + error + " after=" + afterPlayable);
            listener.onFailed(this, playUrl, error, afterPlayable);
        }

        private void complete() {
            if (complete.compareAndSet(false, true)) {
                feed.markComplete();
                if (!reported.get()) {
                    reported.set(true);
                    listener.onPlayable(this, playUrl, total, System.currentTimeMillis() - startedAt);
                }
                listener.onComplete(this, playUrl, total, System.currentTimeMillis() - startedAt);
            }
        }

        /* ───────────── 下载 ───────────── */

        /**
         * 下头 512KB 并解析 moov。true=可以边下边播；false=moov 不在文件头，退回老路径。
         * 注意：返回 true 时 gate 仍然被本任务占着，由 start() 的下载线程在结束时释放。
         */
        boolean prepareHeader() throws Exception {
            HgApi.gateAcquire(foreground);
            boolean hold = false;
            // 拿到闸门时如果已经有前台在等，后台预取立刻放手，别让用户等它下完 512KB
            if (!foreground && HgApi.fgWaiting()) throw new ParkedException();
            try {
                long head = Math.min(total, MOOV_PROBE);
                downloadRange(0, head - 1);
                parseMoov();
                headerReady = true;
                hold = true;
                return true;
            } finally {
                if (!hold) HgApi.gateRelease();
            }
        }

        void start() {
            if (!headerReady) throw new IllegalStateException("header not ready");
            Thread dl = new Thread(this::downloadLoop, "hgprog-dl");
            dl.setDaemon(true);
            dl.start();
        }

        private boolean shouldPark() {
            return !foreground && !complete.get() && !dead.get()
                    && total > playableAt + PARK_EXTRA
                    && feed.readyEnd >= playableAt + PARK_EXTRA;
        }

        /** 让出下载位：断开当前连接、保留已下/已解的部分，等用户真要看时再续。 */
        void park() {
            if (complete.get() || dead.get() || parked) return;
            stopNow = true;
            parked = true;
            HttpURLConnection c = activeConn;
            if (c != null) {
                try { c.disconnect(); } catch (Throwable ignored) { }
            }
            Log.d("DFZPLAY", "stream parked at " + (feed.readyEnd / 1024) + "/" + (total / 1024) + "KB");
        }

        /** 用户正在等这一集：把它从预取升成前台，别再给别的请求让位。 */
        void promote() { foreground = true; }

        /** 用户真的播到这一集了：恢复下载剩余的段。 */
        void resume() {
            if (complete.get() || dead.get()) return;
            if (!parked) return;
            if (HgApi.preemptedByOther(this)) return;
            if (!resuming.compareAndSet(false, true)) return;
            foreground = true;
            parked = false;
            stopNow = false;
            Thread t = new Thread(() -> {
                boolean held = false;
                try {
                    HgApi.gateAcquire(true);
                    held = true;
                    Log.i("DFZPLAY", "stream resume from " + (feed.readyEnd / 1024) + "KB");
                    downloadRemaining();
                } catch (Throwable e) {
                    Log.w("DFZPLAY", "stream resume fail " + e.getMessage(), e);
                    fail(e.getMessage(), reported.get());
                } finally {
                    if (held) HgApi.gateRelease();
                    resuming.set(false);
                }
            }, "hgprog-resume");
            t.setDaemon(true);
            t.start();
        }

        private void downloadRemaining() throws Exception {
            if (dead.get()) throw new Exception(error == null ? "已取消" : error);
            if (hasRange(0, total)) return;
            int parts = 4;
            long each = ((total + parts - 1) / parts + BLOCK - 1) / BLOCK * BLOCK;
            List<Thread> ts = new ArrayList<>();
            for (int i = 0; i < parts; i++) {
                long from = i * each;
                final long a = from;
                final long b = Math.min(total - 1, from + each - 1);
                if (a > b) break;
                if (hasRange(a, b)) continue;
                Thread t = new Thread(() -> {
                    try { downloadRange(a, b); }
                    catch (Throwable e) {
                        if (!(e instanceof ParkedException)) fail("补段失败：" + e.getMessage(), reported.get());
                    }
                }, "hgprog-fill" + i);
                t.setDaemon(true);
                ts.add(t);
                t.start();
            }
            for (Thread t : ts) t.join();
            Log.i("DFZPLAY", "stream resume done " + (feed.readyEnd / 1024) + "/" + (total / 1024) + "KB");
        }

        private void downloadLoop() {
            long t0 = System.currentTimeMillis();
            try {
                // 收尾线程先起：它从 0 往后解，后面的下载继续进行
                Thread fin = new Thread(this::finalizeLoop, "hgprog-fin");
                fin.setDaemon(true);
                fin.start();

                long head = Math.min(total, MOOV_PROBE);
                long prefix = Math.min(total, PREFIX);
                if (prefix > head) downloadRange(head, prefix - 1);

                if (shouldPark()) { park(); return; }

                if (total > prefix) {
                    long rest = total - prefix;
                    long each = ((rest + TAIL_PARTS - 1) / TAIL_PARTS + BLOCK - 1) / BLOCK * BLOCK;
                    List<Thread> ts = new ArrayList<>();
                    for (int i = 0; i < TAIL_PARTS; i++) {
                        long from = prefix + i * each;
                        final long a = from;
                        final long b = Math.min(total - 1, from + each - 1);
                        if (a > b) break;
                        Thread t = new Thread(() -> {
                            try { downloadRange(a, b); }
                            catch (Throwable e) {
                                if (e instanceof ParkedException || e.getMessage() != null && e.getMessage().contains("已取消")) return;
                                fail("片源下载中断：" + e.getMessage(), reported.get());
                            }
                        }, "hgprog-part" + i);
                        t.setDaemon(true);
                        ts.add(t);
                        t.start();
                    }
                    for (Thread t : ts) t.join();
                }
                Log.i("DFZPLAY", "stream download done " + (System.currentTimeMillis() - t0) + "ms "
                        + (total / 1024) + "KB");
            } catch (ParkedException pe) {
                park();
            } catch (Throwable e) {
                Log.w("DFZPLAY", "stream download fail " + e.getMessage(), e);
                fail(e.getMessage(), reported.get());
            } finally {
                HgApi.gateRelease();
            }
        }

        private void downloadRange(long from, long to) throws Exception {
            if (from > to) return;
            // 已经全部到盘的段直接跳过（重试/后台补段时常见）
            if (hasRange(from, to)) return;
            Exception last = null;
            for (int attempt = 0; attempt < 3; attempt++) {
                if (dead.get()) throw new Exception(error == null ? "已取消" : error);
                if (parked || stopNow) throw new ParkedException();
                if (!foreground && headerReady && reported.get() && HgApi.fgWaiting()) throw new ParkedException();
                // 用户可能在下载途中从 Wi‑Fi 切到移动数据：每段开新连接前都过一遍策略，
                // 不能只在起播时检查一次。
                if (!NetPolicy.allowed()) {
                    throw new Exception("已设为「仅 Wi‑Fi」，当前不是 Wi‑Fi，下载已暂停");
                }
                HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
                activeConn = c;
                try {
                    c.setConnectTimeout(8000);
                    c.setReadTimeout(8000);
                    c.setInstanceFollowRedirects(true);
                    c.setRequestProperty("User-Agent", ua != null && !ua.isEmpty()
                            ? ua : "Mozilla/5.0 (Linux; Android 15)");
                    c.setRequestProperty("Accept", "*/*");
                    c.setRequestProperty("Accept-Encoding", "identity");
                    c.setRequestProperty("Range", "bytes=" + from + "-" + to);
                    if (referer != null && !referer.isEmpty()) c.setRequestProperty("Referer", referer);
                    int code = c.getResponseCode();
                    if (code != 206) throw new Exception("分段 HTTP " + code);
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[BLOCK];
                        long pos = from;
                        while (pos <= to) {
                            if (dead.get()) throw new Exception("已取消");
                            int want = (int) Math.min(buf.length, to - pos + 1);
                            int got = 0;
                            while (got < want) {
                                int n = in.read(buf, got, want - got);
                                if (n <= 0) break;
                                got += n;
                            }
                            if (got <= 0) break;
                            // 所有分段都对齐到 BLOCK（最后一段除外），一个块只会由一个线程写，
                            // 写完整块才标记，避免「写了半块就报已到」导致解密读到半截样本。
                            if ((pos % BLOCK) != 0 || (got != BLOCK && pos + got != total)) {
                                throw new Exception("分段边界不对 " + pos + "+" + got);
                            }
                            int bi = (int) (pos / BLOCK);
                            if (!hasBlock(bi)) {
                                synchronized (fileLock) {
                                    try (RandomAccessFile raf = new RandomAccessFile(file, "rw")) {
                                        raf.seek(pos);
                                        raf.write(buf, 0, got);
                                    }
                                }
                                markBlock(bi);
                            }
                            pos += got;
                            // 有前台在等就立刻让位：64KB 一块，最多让 64KB 的时间，
                            // 不跟正在播的那一集抢 CDN 带宽。
                            if ((!foreground && headerReady && reported.get() && HgApi.fgWaiting()) || stopNow) {
                                throw new ParkedException();
                            }
                        }
                        if (pos <= to) throw new Exception("分段不完整 " + pos + "/" + (to + 1));
                    }
                    return;
                } catch (Exception e) {
                    if (e instanceof ParkedException) throw e;
                    last = e;
                    if (dead.get()) throw e;
                    Log.w("DFZPLAY", "range retry " + from + "-" + to + " " + e.getMessage());
                    sleep(300 * (attempt + 1));
                } finally {
                    if (activeConn == c) activeConn = null;
                    try { c.disconnect(); } catch (Exception ignored) { }
                }
            }
            throw last == null ? new Exception("分段下载失败") : last;
        }

        /* ───────────── moov / 样本表 ───────────── */

        private void parseMoov() throws Exception {
            awaitRange(0, Math.min(total, MOOV_PROBE), 20000);
            HgDecrypt.Box moov;
            try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
                moov = HgDecrypt.findMoov(raf, Math.min(file.length(), MOOV_PROBE));
                if (moov == null) throw new NotFastStart("moov 不在文件头");
                if (moov.end() > Math.min(file.length(), MOOV_PROBE)) {
                    throw new NotFastStart("moov 超出预读段");
                }
                byte[] mb = new byte[(int) moov.size];
                raf.seek(moov.start);
                raf.readFully(mb);
                HgDecrypt.View v = new HgDecrypt.View(mb, moov.start);
                List<HgDecrypt.Box> top = HgDecrypt.parseBoxes(v, moov.start, moov.start + moov.size, 0);
                if (top.isEmpty()) throw new Exception("moov 解析失败");
                HgDecrypt.Box root = top.get(0);

                List<HgDecrypt.Track> tracks = new ArrayList<>();
                for (HgDecrypt.Box c : root.kids) {
                    if (!c.type.equals("trak")) continue;
                    HgDecrypt.Track t = HgDecrypt.readTrack(v, c);
                    if (t.sampleCount > 0 && !t.ivs.isEmpty()) tracks.add(t);
                }
                if (tracks.isEmpty()) throw new Exception("无加密轨");
                if (tracks.get(0).offsets.length == 0) throw new Exception("样本表为空");

                // 先拿首个视频样本做密钥自证（只解密到内存，不写盘；
                // 写盘留给收尾线程，避免同一个样本被解两次）
                HgDecrypt.Track video = tracks.get(0);
                for (HgDecrypt.Track t : tracks) if ("vide".equals(t.handler)) { video = t; break; }
                int probe = -1;
                for (int i = 0; i < video.sampleCount && i < 8; i++) {
                    if (video.sizes[i] >= 64 && video.offsets[i] + video.sizes[i] <= total) { probe = i; break; }
                }
                if (probe < 0) throw new Exception("无可用探测样本");
                awaitRange(video.offsets[probe], video.offsets[probe] + video.sizes[probe], 20000);
                byte[] sample = new byte[(int) video.sizes[probe]];
                try (RandomAccessFile raf2 = new RandomAccessFile(file, "r")) {
                    raf2.seek(video.offsets[probe]);
                    raf2.readFully(sample);
                }
                initCipher();
                byte[] plain = HgDecrypt.ctr(cipher, keySpec,
                        HgDecrypt.counterFor(video, video.constantIv != null ? video.constantIv
                                : (video.ivs.isEmpty() ? null : video.ivs.get(0)), probe), sample, 0, sample.length);
                if (!HgDecrypt.avccSelfOk(plain, sample.length)) {
                    throw new Exception("content key 与密文不匹配");
                }

                // 减壳：加密信令盒原地改成 free，样本条目改回明文类型
                try (RandomAccessFile rw = new RandomAccessFile(file, "rw")) {
                    HgDecrypt.stripFree(rw, v, root);
                }
                HgDecrypt.defangColr(file);

                // 汇总所有样本（按文件偏移升序），收尾线程按这个顺序解密
                List<Sample> list = new ArrayList<>();
                for (HgDecrypt.Track t : tracks) {
                    String base = t.constantIv != null ? t.constantIv
                            : (t.ivs.isEmpty() ? null : t.ivs.get(0));
                    for (int i = 0; i < t.sampleCount && i < t.offsets.length; i++) {
                        long off = t.offsets[i];
                        long sz = t.sizes[i];
                        if (sz <= 0 || off + sz > total) continue;
                        Sample s = new Sample();
                        s.off = off;
                        s.size = (int) sz;
                        s.track = t;
                        s.index = i;
                        list.add(s);
                    }
                }
                Collections.sort(list, new Comparator<Sample>() {
                    public int compare(Sample a, Sample b) { return Long.compare(a.off, b.off); }
                });
                if (list.isEmpty()) throw new Exception("没有可解样本");
                samples = list;
                firstSampleOff = list.get(0).off;
                moovBox = root;
                moovView = v;
                long extra = Math.min(PLAYABLE_BYTES, Math.max(512 * 1024, total / 4));
                playableAt = Math.min(total, firstSampleOff + extra);
                Log.i("DFZPLAY", "stream moov ok " + moov.size / 1024 + "KB samples=" + list.size()
                        + " first=" + firstSampleOff + " playableAt=" + playableAt);
            }
        }

        private void initCipher() throws Exception {
            if (cipher != null) return;
            aesKey = new byte[16];
            String k = key == null ? "" : key.trim();
            if (k.length() < 32) throw new Exception("content key 长度不对");
            for (int i = 0; i < 16; i++) aesKey[i] = (byte) Integer.parseInt(k.substring(i * 2, i * 2 + 2), 16);
            keySpec = new SecretKeySpec(aesKey, "AES");
            cipher = Cipher.getInstance("AES/CTR/NoPadding");
        }

        /* ───────────── 顺序解密（readyEnd 只增不减） ───────────── */

        private void finalizeLoop() {
            try {
                initCipher();
                finRaf = new RandomAccessFile(file, "rw");
                long pos = 0;
                // moov 区已经落地且已经减壳，可以直接读
                if (moovBox != null) {
                    pos = moovBox.end();
                    markReady(pos);
                }
                for (Sample s : samples) {
                    if (dead.get()) throw new Exception(error == null ? "已取消" : error);
                    if (s.off < pos) continue;
                    if (s.off > pos) {
                        awaitRange(pos, s.off, 25000);
                        markReady(s.off);
                        pos = s.off;
                    }
                    awaitRange(s.off, s.off + s.size, 25000);
                    decryptSample(s);
                    pos = s.off + s.size;
                    markReady(pos);
                }
                if (pos < total) {
                    awaitRange(pos, total, 25000);
                    markReady(total);
                }
                complete();
            } catch (Throwable e) {
                Log.w("DFZPLAY", "finalize fail " + e.getMessage(), e);
                fail(e.getMessage(), reported.get());
            } finally {
                try { if (finRaf != null) finRaf.close(); } catch (Throwable ignored) { }
                finRaf = null;
            }
        }

        private void decryptSample(Sample s) throws Exception {
            byte[] ct = new byte[s.size];
            synchronized (fileLock) {
                finRaf.seek(s.off);
                finRaf.readFully(ct);
                String base = s.track.constantIv != null ? s.track.constantIv
                        : (s.track.ivs.isEmpty() ? null : s.track.ivs.get(0));
                byte[] pt = HgDecrypt.ctr(cipher, keySpec,
                        HgDecrypt.counterFor(s.track, base, s.index), ct, 0, ct.length);
                finRaf.seek(s.off);
                finRaf.write(pt);
            }
        }

        private void sleep(long ms) {
            try { Thread.sleep(ms); } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private HgProgressive() {}
}
