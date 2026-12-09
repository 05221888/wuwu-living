package com.wuwu.dafeizhu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** DSH 干完活的系统通知：点开直接进工作台。 */
final class DshNotify {

    private static final String CHANNEL = "dafeizhu-dsh-task";
    private static final String CH_WORK = "dafeizhu-dsh-work";
    private static final int NID = 21;
    private static final int NID_WORK = 22;

    private DshNotify() {}

    private static void channel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL, "DSH 任务", NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("DSH 干完活时提醒你");
        ch.enableVibration(true);
        ch.setShowBadge(true);
        nm.createNotificationChannel(ch);
    }



    private static void workChannel(Context c) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CH_WORK, "DSH 工作中", NotificationManager.IMPORTANCE_DEFAULT);
        ch.setDescription("DSH 干活时在状态栏显示小猪");
        ch.setSound(null, null);
        ch.enableVibration(false);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
    }

    private static android.os.Bundle promotedExtras() {
        android.os.Bundle b = new android.os.Bundle();
        b.putBoolean("android.requestPromotedOngoing", true);
        return b;
    }

    /** 干活中：状态栏挂小猪图标，标题写「DSH 工作中」。 */
    static void working(Context c, String title) {
        workChannel(c);
        String name = title == null || title.isEmpty() ? "正在干活" : title;
        Intent open = new Intent(c, RoomWebActivity.class);
        open.setAction(RoomWebActivity.ACTION_ROOM_DSH);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 22, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CH_WORK) : new Notification.Builder(c);
        int icon = c.getResources().getIdentifier("ic_stat_pig", "drawable", c.getPackageName());
        b.setSmallIcon(icon != 0 ? icon : c.getApplicationInfo().icon)
                // Android 16 实时更新：让系统把它提升到状态栏 / 锁屏 / HyperOS 超级岛
                .addExtras(promotedExtras())
                .setWhen(System.currentTimeMillis()).setShowWhen(true).setUsesChronometer(true)
                .setProgress(0, 0, true)
                .setContentTitle("DSH 工作中")
                .setContentText(name)
                .setContentIntent(pi)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setPriority(Notification.PRIORITY_DEFAULT)
                .setCategory(Notification.CATEGORY_PROGRESS);
        try {
            java.lang.reflect.Method m = Notification.Builder.class.getMethod("setShortCriticalText", String.class);
            m.invoke(b, "DSH 工作中");
        } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NID_WORK, b.build());
        } catch (Throwable ignored) {}
    }

    static void cancelWork(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NID_WORK);
        } catch (Throwable ignored) {}
    }

    static void done(Context c, String title, int seconds) {
        channel(c);
        String name = title == null || title.isEmpty() ? "DSH 任务" : title;
        String dur = seconds <= 0 ? "" : "用时 " + human(seconds);
        String text = dur.isEmpty() ? "干完了，点开看结果" : dur + " · 点开看结果";

        Intent open = new Intent(c, RoomWebActivity.class);
        // 不能带任何 String extra：MIUI 通知聚合会把 extra 值当 IBinder 解析，崩了就拦通知。
        open.setAction(RoomWebActivity.ACTION_ROOM_DSH);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent pi = PendingIntent.getActivity(c, 21, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, CHANNEL)
                : new Notification.Builder(c);
        b.setSmallIcon(c.getApplicationInfo().icon)
                .setContentTitle("DSH 干完了")
                .setContentText(name + " · " + text)
                .setStyle(new Notification.BigTextStyle().bigText(name + "\n" + text))
                .setContentIntent(pi)
                // MIUI 会拦掉本应用的非前台常驻通知（blocked by assistant request），
                // 所以用 ongoing，进 DSH 时主动 cancel。
                .setOngoing(true)
                .setTimeoutAfter(20 * 60 * 1000L)
                .setShowWhen(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .setPriority(Notification.PRIORITY_HIGH);
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NID, b.build());
        } catch (Throwable ignored) {}
    }

    static void cancel(Context c) {
        try {
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.cancel(NID);
        } catch (Throwable ignored) {}
    }

    private static String human(int s) {
        if (s < 60) return s + " 秒";
        int m = s / 60, r = s % 60;
        if (m < 60) return r == 0 ? m + " 分钟" : m + " 分 " + r + " 秒";
        int h = m / 60;
        return h + " 小时 " + (m % 60) + " 分";
    }
}
