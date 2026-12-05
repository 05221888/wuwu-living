package com.wuwu.dafeizhu;

import android.net.Uri;

import java.io.File;

final class MediaItem {
    long id;
    String title = "";
    String artist = "";
    String path = "";
    String display = "";
    long duration;
    long size;
    long albumId;
    boolean video;
    Uri uri;
    String url = "";      // 在线源直链
    String cover = "";
    String musicId = "";  // 在线歌曲 id，播放时再换直链

    String gloss() {
        if (title == null || title.isEmpty()) return "?";
        char c = title.trim().charAt(0);
        return String.valueOf(Character.toUpperCase(c));
    }

    File file() {
        return path == null || path.isEmpty() ? null : new File(path);
    }

    String fileName() {
        if (display != null && !display.isEmpty()) return display;
        File f = file();
        return f == null ? title : f.getName();
    }
}
