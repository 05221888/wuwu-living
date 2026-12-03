package com.wuwu.dafeizhu;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 看视频的源：多个采集站并发搜，同名合并，点开再取线路。 */
final class VodApi {

    private VodApi() {}

    static final class Site {
        final String id, name, api;

        Site(String id, String name, String api) {
            this.id = id;
            this.name = name;
            this.api = api;
        }
    }

    static final Site[] SITES = {
            new Site("ffzy", "非凡", "https://api.ffzyapi.com/api.php/provide/vod/"),
            new Site("modu", "魔都", "https://caiji.moduapi.cc/api.php/provide/vod/"),
            new Site("bdzy", "百度", "https://api.apibdzy.com/api.php/provide/vod/"),
            new Site("uku", "U酷", "https://api.ukuapi88.com/api.php/provide/vod/")
    };

    static final class Line {
        String site = "";
        String from = "";
        String playUrl = "";
    }

    static final class Drama {
        String name = "";
        String year = "";
        String remarks = "";
        String pic = "";
        final List<Line> lines = new ArrayList<>();

        String sub() {
            StringBuilder sb = new StringBuilder();
            if (!year.isEmpty()) sb.append(year);
            if (!remarks.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(remarks);
            }
            if (!lines.isEmpty()) {
                if (sb.length() > 0) sb.append(" · ");
                sb.append(lines.size()).append(" 条线路");
            }
            return sb.toString();
        }
    }

    static final class Ep {
        String name = "";
        String addr = "";
        String site = "";
        String host = "";
    }

    /** 多源并发搜索，按片名合并。 */
    static List<Drama> search(String keyword) {
        final Map<String, Drama> merged = new LinkedHashMap<>();
        final CountDownLatch latch = new CountDownLatch(SITES.length);
        final Object lock = new Object();
        for (final Site site : SITES) {
            new Thread(() -> {
                try {
                    String url = site.api + "?ac=detail&wd=" + Net.enc(keyword);
                    JSONObject o = Net.json(url, null);
                    JSONArray list = o.optJSONArray("list");
                    if (list != null) {
                        synchronized (lock) {
                            for (int i = 0; i < list.length(); i++) {
                                JSONObject it = list.optJSONObject(i);
                                if (it == null) continue;
                                String name = it.optString("vod_name");
                                if (name.isEmpty()) continue;
                                Drama d = merged.get(name);
                                if (d == null) {
                                    d = new Drama();
                                    d.name = name;
                                    d.year = it.optString("vod_year");
                                    d.remarks = it.optString("vod_remarks");
                                    d.pic = it.optString("vod_pic");
                                    merged.put(name, d);
                                }
                                Line l = new Line();
                                l.site = site.name;
                                l.from = it.optString("vod_play_from");
                                l.playUrl = it.optString("vod_play_url");
                                if (!l.playUrl.isEmpty()) d.lines.add(l);
                            }
                        }
                    }
                } catch (Throwable ignored) {
                } finally {
                    latch.countDown();
                }
            }, "vod-" + site.id).start();
        }
        try {
            latch.await();
        } catch (InterruptedException ignored) {}
        return new ArrayList<>(merged.values());
    }

    /** 取一部片的所有线路、每条线路的分集。 */
    static List<Ep> episodes(Drama d) {
        List<Ep> out = new ArrayList<>();
        for (Line line : d.lines) {
            String[] groups = line.playUrl.split("\\$\\$\\$");
            String from = line.from.split("\\$\\$\\$")[0];
            for (String group : groups) {
                if (group.isEmpty()) continue;
                for (String part : group.split("#")) {
                    int cut = part.indexOf('$');
                    if (cut <= 0) continue;
                    String epName = part.substring(0, cut).trim();
                    String addr = part.substring(cut + 1).trim();
                    if (addr.isEmpty() || "".equals(addr)) continue;
                    Ep ep = new Ep();
                    ep.name = epName.isEmpty() ? "正片" : epName;
                    ep.addr = addr;
                    ep.site = line.site + (from.isEmpty() ? "" : "·" + from);
                    ep.host = hostOf(addr);
                    out.add(ep);
                }
            }
        }
        return out;
    }

    private static String hostOf(String addr) {
        try {
            java.net.URL u = new java.net.URL(addr);
            return u.getProtocol() + "://" + u.getHost();
        } catch (Exception e) {
            return "";
        }
    }

    private static final Pattern M3U8 = Pattern.compile("https?://[^\"'\\s]+?\\.m3u8[^\"'\\s]*");
    private static final Pattern SHARE_URL = Pattern.compile("const\\s+url\\s*=\\s*\"([^\"]+)\"");

    /** 把采集站给的地址变成真正能播的 m3u8。 */
    static String resolve(Ep ep) {
        String addr = ep.addr;
        if (addr.contains(".m3u8")) {
            if (addr.startsWith("http")) return addr;
            return ep.host + (addr.startsWith("/") ? addr : "/" + addr);
        }
        if (addr.contains("/share/")) {
            try {
                android.util.Log.i("dafeizhu", "share " + addr);
                String html = Net.get(addr, null);
                android.util.Log.i("dafeizhu", "share html " + html.length());
                if (html.length() < 200) android.util.Log.i("dafeizhu", "share body " + html);
                Matcher m = SHARE_URL.matcher(html);
                if (m.find()) {
                    String u = m.group(1);
                    if (u.startsWith("http")) return u;
                    return ep.host + (u.startsWith("/") ? u : "/" + u);
                }
                Matcher m2 = M3U8.matcher(html);
                if (m2.find()) return m2.group();
            } catch (Exception e) {
                android.util.Log.e("dafeizhu", "share fail " + addr, e);
            }
        }
        android.util.Log.i("dafeizhu", "no url for " + addr);
        return null;
    }
}
