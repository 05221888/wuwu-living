package com.wuwu.dafeizhu;

import java.io.*;
import java.security.MessageDigest;
import java.util.*;
import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 红果片源解密：CENC AES-128-CTR 逐样本解密 + 原地减壳。
 *
 * 设计要点（与桌面端 core/mp4.js 同一套算法，但改成纯 Java 以便在手机上独立完成）：
 *  1. 只把 moov 段读进内存（几 MB），样本按区间随机读写 —— 峰值内存与视频大小无关；
 *  2. 减壳不做「缩盒 + 平移偏移」，而是把加密信令盒原地改成同尺寸 free：
 *     mdat 位置一个字节都不动，所有 stco 偏移天然继续有效，风险远低于重排；
 *  3. 先自证再解密：拿首个样本试解，AVCC 长度链走不通就判定 key 不对，绝不写坏文件。
 */
public final class HgDecrypt {

    // ==================== 盒结构 ====================

    static final Set<String> CONTAINERS = new HashSet<>(Arrays.asList(
            "moov","trak","mdia","minf","stbl","edts","dinf","udta","mvex","moof","traf"));

    static final class Box {
        String type; long start; int headerSize; long size; int depth;
        final List<Box> kids = new ArrayList<>();
        long end() { return start + size; }
        long payload() { return start + headerSize; }
    }

    /** moov 段字节 + 它在文件中的绝对起点。 */
    static final class View {
        final byte[] b; final long base;
        View(byte[] b, long base) { this.b = b; this.base = base; }
        int at(long fileOff) {
            long i = fileOff - base;
            if (i < 0 || i >= b.length) return 0;
            return b[(int) i] & 0xFF;
        }
        long u32(long p) { return ((long)at(p)<<24) | (at(p+1)<<16) | (at(p+2)<<8) | at(p+3); }
        long u64(long p) { return (u32(p) << 32) | u32(p + 4); }
        int u16(long p) { return (at(p) << 8) | at(p + 1); }
        String latin1(long from, long to) {
            StringBuilder sb = new StringBuilder();
            for (long i = from; i < to; i++) sb.append((char) at(i));
            return sb.toString();
        }
        String hex(long from, long to) {
            StringBuilder sb = new StringBuilder();
            for (long i = from; i < to; i++) sb.append(String.format("%02x", at(i)));
            return sb.toString();
        }
    }

    static List<Box> parseBoxes(View v, long offset, long end, int depth) {
        List<Box> out = new ArrayList<>();
        long p = offset;
        while (p + 8 <= end) {
            long size = v.u32(p);
            String type = v.latin1(p + 4, p + 8);
            int hs = 8;
            if (size == 1) {
                if (p + 16 > end) break;
                size = v.u64(p + 8);
                hs = 16;
            } else if (size == 0) {
                size = end - p;
            }
            if (size < hs || p + size > end) break;
            Box box = new Box();
            box.type = type; box.start = p; box.headerSize = hs; box.size = size; box.depth = depth;
            if (CONTAINERS.contains(type)) {
                box.kids.addAll(parseBoxes(v, box.payload(), box.end(), depth + 1));
            } else if (type.equals("stsd")) {
                box.kids.addAll(parseBoxes(v, box.payload() + 8, box.end(), depth + 1));
            }
            out.add(box);
            p += size;
        }
        return out;
    }

    static Box findBox(Box root, String type) {
        if (root == null) return null;
        if (root.type.equals(type)) return root;
        for (Box c : root.kids) {
            Box hit = findBox(c, type);
            if (hit != null) return hit;
        }
        return null;
    }

    /** 顶层扫盒，定位 moov。 */
    static Box findMoov(RandomAccessFile raf, long fileLen) throws IOException {
        byte[] hdr = new byte[16];
        long p = 0;
        while (p + 8 <= fileLen) {
            raf.seek(p);
            raf.readFully(hdr, 0, 8);
            long size = ((long)(hdr[0]&0xFF)<<24)|((hdr[1]&0xFF)<<16)|((hdr[2]&0xFF)<<8)|(hdr[3]&0xFF);
            String type = new String(hdr, 4, 4, "ISO-8859-1");
            int hs = 8;
            if (size == 1) {
                raf.readFully(hdr, 8, 8);
                size = (((long)(hdr[8]&0xFF))<<56)|(((long)(hdr[9]&0xFF))<<48)|(((long)(hdr[10]&0xFF))<<40)
                     |(((long)(hdr[11]&0xFF))<<32)|(((long)(hdr[12]&0xFF))<<24)|(((long)(hdr[13]&0xFF))<<16)
                     |(((long)(hdr[14]&0xFF))<<8)|(hdr[15]&0xFF);
                hs = 16;
            } else if (size == 0) {
                size = fileLen - p;
            }
            if (size < hs || p + size > fileLen) return null;
            if (type.equals("moov")) {
                Box b = new Box();
                b.type = "moov"; b.start = p; b.headerSize = hs; b.size = size; b.depth = 0;
                return b;
            }
            p += size;
        }
        return null;
    }

    // ==================== 轨道信息 ====================

    static final class Track {
        String handler = "";
        long sampleCount;
        long[] sizes = new long[0];
        long[] offsets = new long[0];
        List<String> ivs = new ArrayList<>();
        String constantIv = null;
        int tencIvSize = 16;
    }

    static Track readTrack(View v, Box trak) {
        Track t = new Track();
        Box mdia = findBox(trak, "mdia");
        Box hdlr = mdia == null ? null : findBox(mdia, "hdlr");
        if (hdlr != null) t.handler = v.latin1(hdlr.payload() + 8, hdlr.payload() + 12);

        Box stbl = findBox(trak, "stbl");
        if (stbl == null) return t;

        // stsz
        List<Long> sizes = new ArrayList<>();
        Box stsz = findBox(stbl, "stsz");
        if (stsz != null) {
            long p = stsz.payload() + 4;
            long uniform = v.u32(p);
            long count = v.u32(p + 4);
            for (long i = 0; i < count; i++) {
                sizes.add(uniform > 0 ? uniform : v.u32(p + 8 + i * 4));
            }
        }

        // stsc
        List<long[]> stsc = new ArrayList<>();
        Box stscBox = findBox(stbl, "stsc");
        if (stscBox != null) {
            long p = stscBox.payload() + 4;
            long n = v.u32(p);
            for (long i = 0; i < n; i++) {
                long q = p + 4 + i * 12;
                stsc.add(new long[]{ v.u32(q), v.u32(q + 4), v.u32(q + 8) });
            }
        }

        // stco / co64
        List<Long> chunks = new ArrayList<>();
        Box stco = findBox(stbl, "stco");
        if (stco != null) {
            long p = stco.payload() + 4;
            long n = v.u32(p);
            for (long i = 0; i < n; i++) chunks.add(v.u32(p + 4 + i * 4));
        } else {
            Box co64 = findBox(stbl, "co64");
            if (co64 != null) {
                long p = co64.payload() + 4;
                long n = v.u32(p);
                for (long i = 0; i < n; i++) chunks.add(v.u64(p + 4 + i * 8));
            }
        }

        // 展开成逐样本偏移
        List<Long> offs = new ArrayList<>();
        for (int e = 0; e < stsc.size(); e++) {
            long[] cur = stsc.get(e);
            long lastChunk = (e + 1 < stsc.size()) ? stsc.get(e + 1)[0] - 1 : chunks.size();
            for (long ch = cur[0]; ch <= lastChunk; ch++) {
                int ci = (int)(ch - 1);
                if (ci < 0 || ci >= chunks.size()) break;
                long off = chunks.get(ci);
                for (long s = 0; s < cur[1]; s++) {
                    int idx = offs.size();
                    if (idx >= sizes.size()) break;
                    offs.add(off);
                    off += sizes.get(idx);
                }
            }
        }
        t.sampleCount = sizes.size();
        t.sizes = new long[sizes.size()];
        for (int i = 0; i < sizes.size(); i++) t.sizes[i] = sizes.get(i);
        t.offsets = new long[offs.size()];
        for (int i = 0; i < offs.size(); i++) t.offsets[i] = offs.get(i);

        // tenc（在 stsd 样本条目内的 sinf 里）
        Box stsd = findBox(stbl, "stsd");
        if (stsd != null) {
            for (Box entry : stsd.kids) {
                int fh = visialFixed(entry.type);
                if (fh < 0) fh = audioFixed(entry.type);
                if (fh < 0) continue;
                List<Box> inner = parseBoxes(v, entry.start + 8 + fh, entry.end(), entry.depth + 1);
                for (Box ib : inner) {
                    if (!ib.type.equals("sinf")) continue;
                    Box tenc = findBox(ib, "tenc");
                    if (tenc == null) continue;
                    long p = tenc.payload();
                    int version = v.at(p);
                    long flags = (v.at(p + 1) << 16) | (v.at(p + 2) << 8) | v.at(p + 3);
                    long q;
                    if (version == 0) { t.tencIvSize = v.at(p + 4); q = p + 5; }
                    else { t.tencIvSize = v.at(p + 9); q = p + 10; }
                    if ((flags & 0x01) != 0) t.constantIv = v.hex(q + 16, q + 16 + t.tencIvSize);
                }
            }
        }

        // senc：逐样本 IV
        Box senc = findBox(stbl, "senc");
        if (senc != null) {
            long p = senc.payload();
            long flags = (v.at(p + 1) << 16) | (v.at(p + 2) << 8) | v.at(p + 3);
            long count = v.u32(p + 4);
            boolean hasSub = (flags & 0x02) != 0;

            // ★ IV 长度必须从 senc 的实际几何反推，不能信 tenc 的声明。
            //   实测这一批片源：tenc 写 16，而 senc 里每条记录只有 8 字节 IV
            //   （后跟 2 字节 subsample 计数）。按 16 读会把两条 IV 连成一串，
            //   解出来的样本自然过不了 AVCC 自证。
            long payloadBytes = senc.end() - (p + 8);
            if (hasSub) payloadBytes = estimateWithoutSubsample(v, p + 8, senc.end(), count);
            int ivSize = count > 0 ? (int) (payloadBytes / count) : 16;
            if (ivSize != 8 && ivSize != 16) ivSize = 16;
            long q = p + 8;
            for (long i = 0; i < count; i++) {
                if (q + ivSize > senc.end()) break;
                t.ivs.add(v.hex(q, q + ivSize));
                q += ivSize;
                if (hasSub) {
                    if (q + 2 > senc.end()) break;
                    int subs = v.u16(q);
                    q += 2 + subs * 6L;
                }
            }
        }
        return t;
    }

    /**
     * 有 subsample 信息时无法直接用长度除出 IV 大小：
     * 先按 16 字节 IV 走一遍，看走完 count 条之后的落点是否正好到盒尾。
     */
    static long estimateWithoutSubsample(View v, long start, long end, long count) {
        long q = start;
        long n = 0;
        while (q + 18 <= end && n < count) {
            int subs = v.u16(q + 16);
            q += 16 + 2 + subs * 6L;
            n++;
        }
        if (q > end) return end - start;
        return q - start;
    }

    static int visialFixed(String t) {
        switch (t) {
            case "encv": case "hvc1": case "hev1": case "avc1": case "av01":
            case "mp4v": case "vp08": case "vp09": case "dvav": case "dva1":
            case "vvc1": case "vvi1": case "bv2C": case "bvc2":
                return 78;
            default: return -1;
        }
    }

    static int audioFixed(String t) {
        switch (t) {
            case "enca": case "mp4a": case "ac-3": case "ec-3":
            case "Opus": case "fLaC": case "samr": case "sawb":
                return 28;
            default: return -1;
        }
    }

    // ==================== AES-128-CTR ====================

    static byte[] ctr(byte[] key, byte[] counter, byte[] data, int off, int len) throws Exception {
        Cipher c = Cipher.getInstance("AES/CTR/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(counter));
        return c.doFinal(data, off, len);
    }

    /** 复用同一个 Cipher 实例：一集上万个样本，每次都 getInstance 要查一遍 provider，
     *  光这一项就能吃掉好几秒。init 换 IV 很便宜，实例必须留着。 */
    static byte[] ctr(Cipher c, SecretKeySpec ks, byte[] counter, byte[] data, int off, int len) throws Exception {
        c.init(Cipher.DECRYPT_MODE, ks, new IvParameterSpec(counter));
        return c.doFinal(data, off, len);
    }

    /** 16 字节 hex IV → 计数器；8 字节 IV 放高 64 位、低 64 位补零。 */
    static byte[] ivToCounter(String hex) {
        byte[] out = new byte[16];
        String h = hex == null ? "" : hex.trim();
        int n = Math.min(h.length(), 32);
        if (n < 32) {
            StringBuilder sb = new StringBuilder(h);
            while (sb.length() < 32) sb.append('0');
            h = sb.toString();
        }
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(h.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    /** base_iv 高 64 位 + index，低 64 位恒 0。 */
    static byte[] baseCounter(String baseIvHex, long index) {
        byte[] out = new byte[16];
        String h = baseIvHex == null ? "" : baseIvHex.trim();
        StringBuilder sb = new StringBuilder(h.substring(0, Math.min(h.length(), 16)));
        while (sb.length() < 16) sb.append('0');
        long hi = Long.parseUnsignedLong(sb.toString(), 16) + index;
        for (int i = 0; i < 8; i++) out[i] = (byte) ((hi >>> (56 - 8 * i)) & 0xFF);
        return out;
    }

    static byte[] counterFor(Track t, String baseIvHex, int i) {
        if (i >= 0 && i < t.ivs.size()) return ivToCounter(t.ivs.get(i));
        return baseCounter(baseIvHex, i);
    }

    /** AVCC 长度链自证：解密对不对，靠它判断，而不是靠「看着像视频」。 */
    static boolean avccSelfOk(byte[] plain, int len) {
        int n = Math.min(plain.length, len > 0 ? len : plain.length);
        if (n < 5) return false;
        if (plain[0] == 0 && plain[1] == 0 && (plain[2] == 1 || (plain[2] == 0 && plain[3] == 1))) return true;
        int off = 0, nals = 0;
        while (off + 5 <= n) {
            long l = ((long)(plain[off]&0xFF)<<24)|((plain[off+1]&0xFF)<<16)|((plain[off+2]&0xFF)<<8)|(plain[off+3]&0xFF);
            if (l <= 0 || off + 4 + l > n) return false;
            if ((plain[off + 4] & 0x80) != 0) return false;
            off += 4 + (int) l;
            if (++nals > 64) return false;
        }
        return nals > 0 && (off == n || n - off <= 3);
    }

    // ==================== 主流程 ====================

    static String sha256(String path) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(path)) {
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte x : md.digest()) sb.append(String.format("%02x", x));
        return sb.toString();
    }

    /**
     * 解密并减壳。返回成品路径。
     *
     * @param encPath 密文（已下载到本地）
     * @param keyHex  32 位 hex content key
     * @param outPath 成品路径
     */
    public static String run(String encPath, String keyHex, String outPath) throws Exception {
        File enc = new File(encPath);
        File out = new File(outPath);
        byte[] key = new byte[16];
        for (int i = 0; i < 16; i++) key[i] = (byte) Integer.parseInt(keyHex.substring(i * 2, i * 2 + 2), 16);
        SecretKeySpec ks = new SecretKeySpec(key, "AES");
        Cipher cipher = Cipher.getInstance("AES/CTR/NoPadding");

        long fileLen = enc.length();

        // ---- 1. 定位 moov 并只把它读进内存 ----
        Box moov;
        try (RandomAccessFile raf = new RandomAccessFile(enc, "r")) {
            moov = findMoov(raf, fileLen);
            if (moov == null) throw new IOException("无 moov 盒");
            byte[] mb = new byte[(int) moov.size];
            raf.seek(moov.start);
            raf.readFully(mb);
            View v = new View(mb, moov.start);
            List<Box> top = parseBoxes(v, moov.start, moov.start + moov.size, 0);
            if (top.isEmpty()) throw new IOException("moov 解析失败");
            moov = top.get(0);

            // ---- 2. 收集加密轨 ----
            List<Track> tracks = new ArrayList<>();
            for (Box c : moov.kids) {
                if (!c.type.equals("trak")) continue;
                Track t = readTrack(v, c);
                if (t.sampleCount > 0 && !t.ivs.isEmpty()) tracks.add(t);
            }
            if (tracks.isEmpty()) throw new IOException("无加密轨");

            Track video = null;
            for (Track t : tracks) if ("vide".equals(t.handler)) { video = t; break; }
            if (video == null) video = tracks.get(0);

            // ---- 3. 先自证：首个样本 AVCC 链通不过就说明 key 不对 ----
            try (RandomAccessFile rw = new RandomAccessFile(enc, "rw")) {
                int probe = -1;
                for (int i = 0; i < video.sampleCount && i < 8; i++) {
                    if (video.sizes[i] >= 64) { probe = i; break; }
                }
                if (probe < 0) throw new IOException("无可用探测样本");
                byte[] sample = new byte[(int) video.sizes[probe]];
                rw.seek(video.offsets[probe]);
                rw.readFully(sample);
                byte[] plain = ctr(cipher, ks, counterFor(video, null, probe), sample, 0, sample.length);
                if (!avccSelfOk(plain, sample.length)) {
                    throw new IOException("content key 与密文不匹配");
                }

                // ---- 4. 逐样本原地解密（只碰样本区间，mdat 结构不动）----
                for (Track t : tracks) {
                    // base IV 只在「没有逐样本 IV」时才用得上；逐样本 IV 优先
                    String base = t.constantIv != null ? t.constantIv
                            : (t.ivs.isEmpty() ? null : t.ivs.get(0));
                    for (int i = 0; i < t.sampleCount; i++) {
                        if (i >= t.offsets.length) break;
                        long off = t.offsets[i];
                        int size = (int) t.sizes[i];
                        if (size <= 0 || off + size > fileLen) continue;
                        byte[] ct = new byte[size];
                        rw.seek(off);
                        rw.readFully(ct);
                        byte[] pt = ctr(cipher, ks, counterFor(t, base, i), ct, 0, size);
                        rw.seek(off);
                        rw.write(pt);
                    }
                }
            }

            // ---- 5. 原地减壳：加密信令盒改成同尺寸 free ----
            //   为什么不用「缩盒 + 平移偏移」：那要把 stco 全部重算，
            //   一个字节算错就整片错位；换成同尺寸 free 则 mdat 位置不动，
            //   所有偏移天然有效。实测 ffmpeg 全片解码通过。
            try (RandomAccessFile rw = new RandomAccessFile(enc, "rw")) {
                stripFree(rw, v, moov);
            }
        }

        // ---- 6. 密文文件直接改名成成品：省掉一次 6~12MB 的全量复制 ----
        //   以前先 copy 再解密副本，等于同一集写两遍盘；现在原地解完改名即可。
        if (!enc.getAbsolutePath().equals(out.getAbsolutePath())) {
            if (out.exists()) out.delete();
            if (!enc.renameTo(out)) {
                // 改名失败（极少见）退回复制，保证调用方拿到的仍是 outPath
                try (InputStream in = new FileInputStream(enc);
                     OutputStream fo = new FileOutputStream(out)) {
                    byte[] buf = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buf)) > 0) fo.write(buf, 0, n);
                }
                enc.delete();
            }
        }
        return outPath;
    }

    /**
     * 把 senc/saio/saiz/pssh/sinf 就地改成 free，并把样本条目类型改回明文类型。
     *
     * 为什么条目类型必须改：条目名是 encv/enca 时播放器会按「这条轨是加密的」
     * 去找 sinf/tenc 取密钥，信令被删掉后它找不到就直接放弃，表现为
     * codec_name=unknown、解码器找不到。改成 frma/hvcC 对应的明文类型
     * （hvc1 / avc1 / av01 / mp4a）后 ffmpeg 才能正常解码。
     */
    static void stripFree(RandomAccessFile rw, View v, Box moov) throws IOException {
        List<Box> targets = new ArrayList<>();
        List<Box> entries = new ArrayList<>();
        collectSignaling(moov, v, targets, entries);
        for (Box b : targets) {
            rw.seek(b.start + 4);
            rw.write("free".getBytes("ISO-8859-1"));
        }
        for (Box entry : entries) {
            String plain = plainEntryType(v, entry);
            if (plain == null) continue;
            rw.seek(entry.start + 4);
            rw.write(plain.getBytes("ISO-8859-1"));
        }
    }

    /**
     * 推断样本条目的明文类型。
     * 权威来源是 sinf/frma 的 data_format；frma 不在时按解码配置盒推断
     * （hvcC→hvc1、avcC→avc1、av1C→av01、esds→mp4a）。
     */
    static String plainEntryType(View v, Box entry) {
        int fh = visialFixed(entry.type);
        if (fh < 0) fh = audioFixed(entry.type);
        if (fh < 0) return null;
        List<Box> inner = parseBoxes(v, entry.start + 8 + fh, entry.end(), entry.depth + 1);
        for (Box ib : inner) {
            if (!ib.type.equals("sinf")) continue;
            List<Box> sk = parseBoxes(v, ib.start + 8, ib.end(), ib.depth + 1);
            for (Box f : sk) {
                if (f.type.equals("frma") && f.size >= 12 && f.headerSize == 8) {
                    String t = v.latin1(f.start + 8, f.start + 12);
                    if (visialFixed(t) > 0 || audioFixed(t) > 0) return t;
                }
            }
        }
        for (Box ib : inner) {
            if (ib.type.equals("hvcC")) return "hvc1";
            if (ib.type.equals("avcC")) return "avc1";
            if (ib.type.equals("av1C")) return "av01";
            if (ib.type.equals("esds")) return "mp4a";
        }
        return null;
    }

    static void collectSignaling(Box box, View v, List<Box> targets, List<Box> entries) {
        for (Box c : box.kids) {
            if (c.type.equals("senc") || c.type.equals("saio")
                    || c.type.equals("saiz") || c.type.equals("pssh")) {
                targets.add(c);
            }
        }
        if (box.type.equals("stsd")) {
            for (Box entry : box.kids) {
                int fh = visialFixed(entry.type);
                if (fh < 0) fh = audioFixed(entry.type);
                if (fh < 0) continue;
                List<Box> inner = parseBoxes(v, entry.start + 8 + fh, entry.end(), entry.depth + 1);
                for (Box ib : inner) {
                    if (ib.type.equals("sinf")) targets.add(ib);
                }
                if (!entries.contains(entry)) entries.add(entry);
            }
        }
        for (Box c : box.kids) collectSignaling(c, v, targets, entries);
    }

    /**
     * 把 moov 里的 colr（颜色信息盒）就地改成 free。
     *
     * 为什么：红果片源带 colr(NCLX)，小米 Android 10 的 libmmparser 在解析它时
     * 会在 ~ColrProperty 里 SIGSEGV，整个 media.extractor 进程直接死掉 ——
     * 表现是播放器整屏白、既没有 prepared 也没有 error，而且之后每次起播都在
     * 「等待 media.extractor」上卡住。colr 只是色彩描述，删掉不影响解码
     * （H.264 的 SPS 里有自己的色彩信息）。改盒类型而不是删盒：尺寸不变，
     * stco 偏移一个字节都不用动，风险最低。
     *
     * @return 干掉了几个 colr
     */
    static int defangColr(File f) {
        int n = 0;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "rw");
            long flen = raf.length();
            long moov = -1, moovSize = 0;
            // moov 可能在头（faststart）也可能在尾（红果这批基本在尾部）
            long[] starts = new long[]{0, Math.max(0, flen - 4 * 1024 * 1024)};
            for (long from : starts) {
                long p = from;
                while (p + 8 <= flen) {
                    raf.seek(p);
                    long sz = raf.readInt() & 0xFFFFFFFFL;
                    byte[] t = new byte[4];
                    raf.readFully(t);
                    String type = new String(t, "ISO-8859-1");
                    if (sz == 1) { raf.seek(p + 8); sz = raf.readLong(); }
                    if (sz < 8 || p + sz > flen) break;
                    if (type.equals("moov")) { moov = p; moovSize = sz; break; }
                    p += sz;
                }
                if (moov >= 0) break;
            }
            if (moov < 0 || moovSize <= 0 || moovSize > 12L * 1024 * 1024) return 0;
            byte[] buf = new byte[(int) moovSize];
            raf.seek(moov);
            raf.readFully(buf);
            for (int i = 4; i + 4 <= buf.length; i++) {
                if (buf[i] != 'c' || buf[i + 1] != 'o' || buf[i + 2] != 'l' || buf[i + 3] != 'r') continue;
                long sz = ((buf[i - 4] & 0xFFL) << 24) | ((buf[i - 3] & 0xFFL) << 16)
                        | ((buf[i - 2] & 0xFFL) << 8) | (buf[i - 1] & 0xFFL);
                if (sz < 8 || sz > 4096) continue;
                raf.seek(moov + i);
                raf.write(new byte[]{'f', 'r', 'e', 'e'});
                n++;
            }
        } catch (Throwable ignored) {
        } finally {
            try { if (raf != null) raf.close(); } catch (Throwable ignored) { }
        }
        return n;
    }


    /** 解密产物是 H.264 还是 H.265：扫 moov 里的样本条目类型（avc1 / hvc1 / hev1）。 */
    static String videoCodec(File f) {
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            long flen = raf.length();
            long moov = -1, moovSize = 0;
            long[] starts = new long[]{0, Math.max(0, flen - 4 * 1024 * 1024)};
            for (long from : starts) {
                long p = from;
                while (p + 8 <= flen) {
                    raf.seek(p);
                    long sz = raf.readInt() & 0xFFFFFFFFL;
                    byte[] t = new byte[4];
                    raf.readFully(t);
                    String type = new String(t, "ISO-8859-1");
                    if (sz == 1) { raf.seek(p + 8); sz = raf.readLong(); }
                    if (sz < 8 || p + sz > flen) break;
                    if (type.equals("moov")) { moov = p; moovSize = sz; break; }
                    p += sz;
                }
                if (moov >= 0) break;
            }
            if (moov < 0 || moovSize <= 0 || moovSize > 12L * 1024 * 1024) return "?";
            byte[] buf = new byte[(int) moovSize];
            raf.seek(moov);
            raf.readFully(buf);
            String s2 = new String(buf, "ISO-8859-1");
            if (s2.contains("hvc1") || s2.contains("hev1")) return "hevc";
            if (s2.contains("avc1") || s2.contains("avc3")) return "h264";
            return "?";
        } catch (Throwable e) { return "?"; }
        finally { try { if (raf != null) raf.close(); } catch (Throwable ignored) { } }
    }
}
