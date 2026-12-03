package com.wuwu.dafeizhu;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.zip.GZIPInputStream;

/** 极简 HTTP，给在线源用。 */
final class Net {

    static final String UA = "Mozilla/5.0 (Linux; Android 13; Pixel 7) AppleWebKit/537.36"
            + " (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36";

    private Net() {}

    static String get(String url, String referer) throws IOException {
        IOException last = null;
        for (int i = 0; i < 2; i++) {
            try {
                return once(url, referer);
            } catch (IOException e) {
                last = e;
            }
        }
        throw last == null ? new IOException("连接失败") : last;
    }

    private static String once(String url, String referer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(10000);
        c.setReadTimeout(18000);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept", "*/*");
        c.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9");
        c.setRequestProperty("Accept-Encoding", "gzip");
        if (referer != null) c.setRequestProperty("Referer", referer);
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

    static JSONObject json(String url, String referer) throws Exception {
        return new JSONObject(get(url, referer));
    }

    static JSONArray array(String url, String referer) throws Exception {
        return new JSONArray(get(url, referer));
    }

    static String enc(String s) {
        try {
            return java.net.URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }
}
