package com.wuwu.dafeizhu;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.GZIPInputStream;

/** 磁力搜索：手机直连站点，自己解析，不经过电脑。 */
final class MagnetSource {

    static final String HOST = "https://www.btbtla.com";
    private static final String UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private MagnetSource() {}

    static final class Hit {
        String title = "";
        String url = "";
    }

    static final class Version {
        String title = "";
        String size = "";
        String url = "";
    }

    // ───────────────────────── HTTP ─────────────────────────

    static String get(String url) throws IOException {
        IOException last = null;
        for (int i = 0; i < 3; i++) {
            try {
                return getOnce(url);
            } catch (IOException e) {
                last = e;
                try {
                    Thread.sleep(400L * (i + 1));
                } catch (InterruptedException ignored) {}
            }
        }
        throw last == null ? new IOException("连接失败") : last;
    }

    private static String getOnce(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(12000);
        c.setReadTimeout(20000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "text/html,application/xhtml+xml");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        c.setRequestProperty("Accept-Encoding", "gzip");
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        if (in == null) throw new IOException("HTTP " + code);
        if ("gzip".equalsIgnoreCase(c.getContentEncoding())) in = new GZIPInputStream(in);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        c.disconnect();
        if (code >= 400) throw new IOException("HTTP " + code);
        return new String(out.toByteArray(), "UTF-8");
    }

    // ───────────────────────── 搜索 ─────────────────────────

    private static final Pattern ITEM = Pattern.compile(
            "<a[^>]+href=\"(/detail/\\d+\\.html)\"[^>]*title=\"([^\"]*)\"");

    static List<Hit> search(String keyword) throws IOException {
        String html = get(HOST + "/search/" + URLEncoder.encode(keyword, "UTF-8"));
        Map<String, Hit> map = new LinkedHashMap<>();
        Matcher m = ITEM.matcher(html);
        while (m.find()) {
            String url = m.group(1);
            if (map.containsKey(url)) continue;
            Hit h = new Hit();
            h.url = HOST + url;
            h.title = text(m.group(2));
            if (!h.title.isEmpty()) map.put(url, h);
        }
        return new ArrayList<>(map.values());
    }

    // ───────────────────────── 版本列表 ─────────────────────────

    private static final Pattern ROW = Pattern.compile(
            "(?s)<a class=\"module-row-text[^\"]*\" href=\"(/tdown/\\d+\\.html)\" title=\"([^\"]*)\">(.{0,700}?)</a>");
    private static final Pattern SIZE = Pattern.compile("\\[([0-9.]+\\s*[KMGT]i?B)\\]",
            Pattern.CASE_INSENSITIVE);

    static List<Version> versions(String detailUrl) throws IOException {
        String html = get(detailUrl);
        List<Version> out = new ArrayList<>();
        Matcher m = ROW.matcher(html);
        while (m.find()) {
            Version v = new Version();
            v.url = HOST + m.group(1);
            v.title = text(m.group(2));
            Matcher s = SIZE.matcher(m.group(3));
            if (s.find()) v.size = s.group(1).replace(" ", "");
            if (!v.title.isEmpty()) out.add(v);
        }
        return out;
    }

    // ───────────────────────── 取磁力 ─────────────────────────

    private static final Pattern MAGNET = Pattern.compile("magnet:\\?xt=urn:btih:[0-9a-zA-Z]+(?:&(?:amp;)?[a-zA-Z]+=[^\"'<>\\s]*)*");

    static String magnet(String tdownUrl) throws IOException {
        String html = get(tdownUrl);
        Matcher m = MAGNET.matcher(html);
        if (!m.find()) return null;
        return m.group().replace("&amp;", "&");
    }

    // ───────────────────────── 小工具 ─────────────────────────

    private static String text(String s) {
        return s.replace("&amp;", "&").replace("&quot;", "\"")
                .replace("&#43;", "+").replace("&#39;", "'")
                .replace("&lt;", "<").replace("&gt;", ">").trim();
    }

    static String hashOf(String magnet) {
        int i = magnet.toLowerCase().indexOf("urn:btih:");
        if (i < 0) return null;
        String s = magnet.substring(i + 9);
        StringBuilder sb = new StringBuilder();
        for (int k = 0; k < s.length(); k++) {
            char ch = s.charAt(k);
            if (Character.isLetterOrDigit(ch)) sb.append(ch);
            else break;
        }
        String raw = sb.toString();
        if (raw.length() == 40) return raw.toUpperCase();
        if (raw.length() == 32) return base32ToHex(raw);
        return null;
    }

    private static String base32ToHex(String b32) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        StringBuilder bits = new StringBuilder();
        for (char c : b32.toUpperCase().toCharArray()) {
            int v = alphabet.indexOf(c);
            if (v < 0) return null;
            String bin = Integer.toBinaryString(v);
            while (bin.length() < 5) bin = "0" + bin;
            bits.append(bin);
        }
        StringBuilder hex = new StringBuilder();
        for (int i = 0; i + 4 <= 160 && i + 4 <= bits.length(); i += 4) {
            hex.append(Integer.toHexString(Integer.parseInt(bits.substring(i, i + 4), 2)));
        }
        return hex.toString().toUpperCase();
    }
}
