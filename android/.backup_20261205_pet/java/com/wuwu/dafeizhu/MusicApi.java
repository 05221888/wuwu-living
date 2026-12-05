package com.wuwu.dafeizhu;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** 听音乐的源：网易云（经 GDStudio 公共接口取数据与直链）。 */
final class MusicApi {

    private static final String API = "https://music-api.gdstudio.xyz/api.php";

    private MusicApi() {}

    static final class Song {
        String id = "";
        String name = "";
        String artist = "";
        String album = "";
        String cover = "";
        long durationMs;
        String playUrl = "";
    }

    static List<Song> search(String keyword) throws Exception {
        String url = API + "?types=search&source=netease&name=" + Net.enc(keyword)
                + "&count=30&pages=1";
        JSONArray arr = Net.array(url, null);
        List<Song> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            Song s = new Song();
            s.id = o.optString("url_id", o.optString("id"));
            s.name = o.optString("name");
            s.album = o.optString("album");
            JSONArray artists = o.optJSONArray("artist");
            if (artists != null) {
                StringBuilder sb = new StringBuilder();
                for (int k = 0; k < artists.length(); k++) {
                    if (k > 0) sb.append(" / ");
                    sb.append(artists.optString(k));
                }
                s.artist = sb.toString();
            }
            String pic = o.optString("pic_id");
            if (!pic.isEmpty()) {
                s.cover = "https://p1.music.126.net/" + pic + ".jpg?param=200y200";
            }
            if (!s.id.isEmpty() && !s.name.isEmpty()) out.add(s);
        }
        return out;
    }

    /** 取 320k 直链，失败再退 128k。 */
    static String url(String id) {
        for (String br : new String[]{"320", "192", "128"}) {
            try {
                JSONObject o = Net.json(API + "?types=url&source=netease&id=" + Net.enc(id)
                        + "&br=" + br, null);
                String u = o.optString("url");
                if (u != null && u.startsWith("http")) return u;
            } catch (Exception ignored) {}
        }
        return null;
    }
}
