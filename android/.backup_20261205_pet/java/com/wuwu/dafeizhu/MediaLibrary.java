package com.wuwu.dafeizhu;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

final class MediaLibrary {

    private static final Set<String> AUDIO_EXT = new HashSet<>();
    private static final Set<String> VIDEO_EXT = new HashSet<>();

    static {
        for (String e : new String[]{".mp3", ".m4a", ".aac", ".flac", ".wav", ".ogg", ".opus", ".wma", ".ape"})
            AUDIO_EXT.add(e);
        for (String e : new String[]{".mp4", ".mkv", ".webm", ".mov", ".avi", ".3gp", ".ts", ".m4v", ".flv"})
            VIDEO_EXT.add(e);
    }

    static final class Result {
        final ArrayList<MediaItem> music = new ArrayList<>();
        final ArrayList<MediaItem> videos = new ArrayList<>();
    }

    private MediaLibrary() {}

    static Result scan(Context ctx) {
        Result r = new Result();
        Set<String> seen = new HashSet<>();
        try {
            scanStore(ctx, true, r.music, seen);
        } catch (Exception ignored) {}
        try {
            scanStore(ctx, false, r.videos, seen);
        } catch (Exception ignored) {}
        scanFiles(r.music, seen, true);
        scanFiles(r.videos, seen, false);
        sort(r.music);
        sort(r.videos);
        return r;
    }

    private static void sort(List<MediaItem> list) {
        Collections.sort(list, (a, b) -> a.title.compareToIgnoreCase(b.title));
    }

    private static void scanStore(Context ctx, boolean audio, List<MediaItem> out, Set<String> seen) {
        ContentResolver cr = ctx.getContentResolver();
        Uri base = audio ? MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                : MediaStore.Video.Media.EXTERNAL_CONTENT_URI;

        String[] cols;
        if (audio) {
            cols = new String[]{
                    MediaStore.Audio.Media._ID,
                    MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DATA,
                    MediaStore.Audio.Media.DISPLAY_NAME,
                    MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.ALBUM_ID};
        } else {
            cols = new String[]{
                    MediaStore.Video.Media._ID,
                    MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DURATION,
                    MediaStore.Video.Media.DATA,
                    MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE};
        }

        String sel = audio ? MediaStore.Audio.Media.IS_MUSIC + "!=0" : null;
        Cursor c = null;
        try {
            c = cr.query(base, cols, sel, null, null);
        } catch (Exception e) {
            String[] slim = audio
                    ? new String[]{MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION,
                    MediaStore.Audio.Media.DISPLAY_NAME, MediaStore.Audio.Media.SIZE,
                    MediaStore.Audio.Media.ALBUM_ID}
                    : new String[]{MediaStore.Video.Media._ID, MediaStore.Video.Media.TITLE,
                    MediaStore.Video.Media.DURATION, MediaStore.Video.Media.DISPLAY_NAME,
                    MediaStore.Video.Media.SIZE};
            c = cr.query(base, slim, sel, null, null);
        }
        if (c == null) return;
        try {
            while (c.moveToNext()) {
                MediaItem m = new MediaItem();
                m.video = !audio;
                m.id = c.getLong(0);
                m.title = str(c, 1);
                int idx = 2;
                if (audio) {
                    m.artist = str(c, 2);
                    idx = 3;
                }
                m.duration = c.getLong(idx);
                idx++;
                m.path = str(c, idx);
                idx++;
                m.display = str(c, idx);
                idx++;
                m.size = c.getLong(idx);
                idx++;
                if (audio && idx < c.getColumnCount()) m.albumId = c.getLong(idx);

                if (m.title == null || m.title.trim().isEmpty()) {
                    m.title = m.display != null ? stripExt(m.display) : "未命名";
                }
                if (m.artist == null || m.artist.trim().isEmpty()
                        || "<unknown>".equalsIgnoreCase(m.artist)) {
                    m.artist = "未知歌手";
                }
                m.uri = Uri.withAppendedPath(base, String.valueOf(m.id));

                String key = key(m);
                if (seen.add(key)) out.add(m);
            }
        } finally {
            c.close();
        }
    }

    private static void scanFiles(List<MediaItem> out, Set<String> seen, boolean audio) {
        File root = Environment.getExternalStorageDirectory();
        if (root == null) return;
        String[] dirs = audio
                ? new String[]{"Music", "Download", "Documents", "Podcasts", "Ringtones", "DCIM"}
                : new String[]{"Movies", "Download", "DCIM", "Pictures", "Documents", "Music"};
        for (String d : dirs) {
            walk(new File(root, d), 0, out, seen, audio);
        }
    }

    private static void walk(File dir, int depth, List<MediaItem> out, Set<String> seen, boolean audio) {
        if (depth > 4 || dir == null) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) {
                if (!f.getName().startsWith(".")) walk(f, depth + 1, out, seen, audio);
                continue;
            }
            String name = f.getName();
            int dot = name.lastIndexOf('.');
            if (dot < 0) continue;
            String ext = name.substring(dot).toLowerCase(Locale.ROOT);
            boolean ok = audio ? AUDIO_EXT.contains(ext) : VIDEO_EXT.contains(ext);
            if (!ok) continue;

            MediaItem m = new MediaItem();
            m.video = !audio;
            m.path = f.getAbsolutePath();
            m.display = name;
            m.title = stripExt(name);
            m.artist = audio ? "本机文件" : "";
            m.size = f.length();
            m.uri = Uri.fromFile(f);
            if (seen.add(key(m))) out.add(m);
        }
    }

    private static String key(MediaItem m) {
        return (m.display == null ? "" : m.display.toLowerCase(Locale.ROOT)) + "|" + m.size;
    }

    private static String str(Cursor c, int i) {
        try {
            return c.getString(i);
        } catch (Exception e) {
            return "";
        }
    }

    private static String stripExt(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }
}
