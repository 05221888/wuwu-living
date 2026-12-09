package com.wuwu.dafeizhu;

import android.system.Os;
import android.system.OsConstants;
import android.system.StructStat;

import org.tukaani.xz.XZInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * 流式 tar 解包：支持 .tar / .tar.gz / .tar.xz，保留符号链接与权限位。
 * 对译自 dsh-Go 的 TarExtractor.kt（MIT，作者 ccch1mneyyy），去掉 Kotlin 语法。
 *
 * 要点：符号链接用 Os.symlink 真建（proot 的 rootfs 依赖它们）；硬链接转成拷贝
 * （app 私有目录没法跨目录硬链接）；字符/块设备与 FIFO 跳过，由 proot 绑定宿主 /dev。
 */
public class TarExtractor {

    public interface Progress {
        void onRead(long compressedBytes);
    }

    private static final int BLOCK = 512;

    private final File root;
    private final Progress progress;
    private final String rootCanonical;
    private final List<File> deferredDirs = new ArrayList<File>();
    private final List<Integer> deferredModes = new ArrayList<Integer>();
    private final byte[] buf = new byte[1 << 16];

    public TarExtractor(File root, Progress progress) throws IOException {
        this.root = root;
        this.progress = progress;
        this.rootCanonical = root.getCanonicalPath();
    }

    public void extract(InputStream raw, String fileName) throws IOException {
        CountingStream counting = new CountingStream(
                new BufferedInputStream(raw, 1 << 16), progress);
        InputStream decoded;
        if (fileName.endsWith(".gz") || fileName.endsWith(".tgz")) {
            decoded = new GZIPInputStream(counting, 1 << 16);
        } else if (fileName.endsWith(".xz")) {
            decoded = new XZInputStream(counting);
        } else {
            decoded = counting;
        }
        extractDecoded(decoded);
    }

    public void extractDecoded(InputStream decoded) throws IOException {
        BufferedInputStream in = new BufferedInputStream(decoded, 1 << 16);
        try {
            readArchive(in);
            // 吃掉 tar 尾部填充，保证整个压缩流被读完（调用方可能在外面算哈希）
            while (in.read(buf) >= 0) { /* drain */ }
        } finally {
            try { in.close(); } catch (IOException ignored) { }
        }
        // 目录权限最后设，否则只读目录建不出内容
        for (int i = deferredDirs.size() - 1; i >= 0; i--) {
            chmod(deferredDirs.get(i), deferredModes.get(i));
        }
    }

    private void readArchive(InputStream in) throws IOException {
        byte[] header = new byte[BLOCK];
        String longName = null;
        String longLink = null;
        String paxPath = null;
        String paxLink = null;
        Long paxSize = null;
        int zeroBlocks = 0;

        while (true) {
            if (!readFully(in, header)) break;
            boolean allZero = true;
            for (int i = 0; i < header.length; i++) {
                if (header[i] != 0) { allZero = false; break; }
            }
            if (allZero) {
                if (++zeroBlocks >= 2) break;
                continue;
            }
            zeroBlocks = 0;

            char type = (char) (header[156] & 0xFF);
            long size = paxSize != null ? paxSize : parseNumber(header, 124, 12);

            if (type == 'L') { longName = readString(in, size); continue; }
            if (type == 'K') { longLink = readString(in, size); continue; }
            if (type == 'x') {
                Map<String, String> pax = parsePax(readString(in, size));
                paxPath = pax.get("path");
                paxLink = pax.get("linkpath");
                String sz = pax.get("size");
                paxSize = sz == null ? null : parseLongOrNull(sz);
                continue;
            }
            if (type == 'g') { skip(in, padded(size)); continue; }

            String name = paxPath != null ? paxPath : (longName != null ? longName : headerName(header));
            String link = paxLink != null ? paxLink : (longLink != null ? longLink : cString(header, 157, 100));

            longName = null; longLink = null; paxPath = null; paxLink = null; paxSize = null;

            int mode = (int) (parseNumber(header, 100, 8) & 0xFFF);
            File target = resolve(name);
            if (target == null) { skip(in, padded(size)); continue; }

            if (type == '5') {
                target.mkdirs();
                deferredDirs.add(target);
                deferredModes.add(mode == 0 ? 0755 : mode);
            } else if (type == '2') {
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                deleteIfExists(target);
                try {
                    Os.symlink(link, target.getPath());
                } catch (android.system.ErrnoException e) {
                    throw new IOException("symlink " + target.getPath() + " -> " + link, e);
                }
            } else if (type == '1') {
                File source = resolve(link);
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                deleteIfExists(target);
                if (source != null && source.isFile()) {
                    FileInputStream src = null;
                    FileOutputStream out = null;
                    try {
                        src = new FileInputStream(source);
                        out = new FileOutputStream(target);
                        byte[] b = new byte[1 << 16];
                        int n;
                        while ((n = src.read(b)) > 0) out.write(b, 0, n);
                    } finally {
                        closeQuietly(src);
                        closeQuietly(out);
                    }
                    chmod(target, mode);
                }
            } else if (type == '0' || type == 0 || type == '7') {
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                deleteIfExists(target);
                FileOutputStream out = null;
                try {
                    out = new FileOutputStream(target);
                    copyExactly(in, out, size);
                } finally {
                    closeQuietly(out);
                }
                skip(in, padded(size) - size);
                chmod(target, mode == 0 ? 0644 : mode);
                continue;
            }
            // '3' 字符设备 / '4' 块设备 / '6' FIFO：跳过
            skip(in, padded(size));
        }
    }

    /** tar 里的路径 → root 下的文件；越界的返回 null。 */
    private File resolve(String name) throws IOException {
        String clean = name.trim();
        while (clean.startsWith("/")) clean = clean.substring(1);
        if (clean.startsWith("./")) clean = clean.substring(2);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        if (clean.isEmpty() || ".".equals(clean)) return null;
        File file = new File(root, clean);
        File parent = file.getParentFile();
        if (parent == null) return null;
        String pc = parent.getCanonicalPath();
        if (!pc.equals(rootCanonical) && !pc.startsWith(rootCanonical + "/")) return null;
        return file;
    }

    private void deleteIfExists(File file) {
        try {
            Os.lstat(file.getPath()); // 存在才是问题；符号链接 lstat 能看见
        } catch (Exception e) {
            return;
        }
        if (file.isDirectory() && !isSymlink(file)) {
            deleteTree(file);
        } else {
            //noinspection ResultOfMethodCallIgnored
            file.delete();
        }
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static boolean isSymlink(File file) {
        try {
            StructStat st = Os.lstat(file.getPath());
            return OsConstants.S_ISLNK(st.st_mode);
        } catch (Exception e) {
            return false;
        }
    }

    private static void chmod(File file, int mode) {
        try { Os.chmod(file.getPath(), mode); } catch (Exception ignored) { }
    }

    private static String headerName(byte[] h) {
        String name = cString(h, 0, 100);
        String magic = new String(h, 257, 5, StandardCharsets.US_ASCII);
        String prefix = "ustar".equals(magic) ? cString(h, 345, 155) : "";
        return prefix.isEmpty() ? name : prefix + "/" + name;
    }

    private static String cString(byte[] h, int off, int len) {
        int end = off;
        int limit = Math.min(off + len, h.length);
        while (end < limit && h[end] != 0) end++;
        return new String(h, off, end - off, StandardCharsets.UTF_8);
    }

    private static long parseNumber(byte[] h, int off, int len) {
        if ((h[off] & 0x80) != 0) { // GNU base-256
            long v = h[off] & 0x7F;
            for (int i = off + 1; i < off + len; i++) v = (v << 8) | (h[i] & 0xFFL);
            return v;
        }
        String s = cString(h, off, len).trim();
        if (s.isEmpty()) return 0;
        try { return Long.parseLong(s, 8); } catch (NumberFormatException e) { return 0; }
    }

    private static Long parseLongOrNull(String s) {
        try { return Long.parseLong(s.trim()); } catch (Exception e) { return null; }
    }

    private static Map<String, String> parsePax(String text) {
        Map<String, String> out = new HashMap<String, String>();
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        int i = 0;
        while (i < bytes.length) {
            int sp = i;
            while (sp < bytes.length && bytes[sp] != ' ') sp++;
            if (sp >= bytes.length) break;
            int len;
            try {
                len = Integer.parseInt(new String(bytes, i, sp - i, StandardCharsets.US_ASCII));
            } catch (NumberFormatException e) {
                break;
            }
            int recLen = len - (sp - i) - 2;
            if (recLen <= 0 || sp + 1 + recLen > bytes.length) break;
            String record = new String(bytes, sp + 1, recLen, StandardCharsets.UTF_8);
            int eq = record.indexOf('=');
            if (eq > 0) out.put(record.substring(0, eq), record.substring(eq + 1));
            i += len;
        }
        return out;
    }

    private String readString(InputStream in, long size) throws IOException {
        if (size <= 0 || size > (64 << 20)) throw new IOException("bad tar header size " + size);
        byte[] b = new byte[(int) size];
        if (!readFully(in, b)) throw new IOException("truncated tar header data");
        skip(in, padded(size) - size);
        int end = b.length;
        while (end > 0 && b[end - 1] == 0) end--;
        return new String(b, 0, end, StandardCharsets.UTF_8);
    }

    private void copyExactly(InputStream in, FileOutputStream out, long size) throws IOException {
        long left = size;
        while (left > 0) {
            int n = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (n < 0) throw new IOException("truncated tar entry");
            out.write(buf, 0, n);
            left -= n;
        }
    }

    private static boolean readFully(InputStream in, byte[] b) throws IOException {
        int off = 0;
        while (off < b.length) {
            int n = in.read(b, off, b.length - off);
            if (n < 0) {
                if (off == 0) return false;
                throw new IOException("truncated tar block");
            }
            off += n;
        }
        return true;
    }

    private void skip(InputStream in, long n) throws IOException {
        long left = n;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r < 0) throw new IOException("truncated tar padding");
            left -= r;
        }
    }

    private static long padded(long size) {
        return (size + BLOCK - 1) / BLOCK * BLOCK;
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c != null) try { c.close(); } catch (IOException ignored) { }
    }

    /** 统计已读压缩字节，用于进度条。 */
    private static final class CountingStream extends FilterInputStream {
        private final Progress progress;
        private long count;

        CountingStream(InputStream in, Progress progress) {
            super(in);
            this.progress = progress;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) advance(1);
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) advance(n);
            return n;
        }

        private void advance(int n) {
            count += n;
            if (progress != null) progress.onRead(count);
        }
    }
}
