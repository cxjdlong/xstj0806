package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;

/**
 * 闹钟守护前台服务：只要有「未到期的闹钟」就让进程常驻（前台服务通知），
 * 防止魅族/小米等系统在锁屏后把 App 杀掉、连 AlarmManager 闹钟一起清掉 → 到点不响。
 * 没有待提醒闹钟时自动停止。
 */
public class GuardService extends Service {

    public static final String CH_GUARD = "hh_alarm_guard";
    public static final int NOTIF_ID = 4200;

    public static void ensure(Context ctx, String nextText) {
        try {
            Intent i = new Intent(ctx, GuardService.class);
            i.putExtra("text", nextText == null ? "" : nextText);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception e) { }
    }

    public static void stop(Context ctx) {
        try { ctx.stopService(new Intent(ctx, GuardService.class)); } catch (Exception e) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            String text = intent == null ? "" : intent.getStringExtra("text");
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                NotificationChannel ch = new NotificationChannel(CH_GUARD, "闹钟守护", NotificationManager.IMPORTANCE_LOW);
                ch.setShowBadge(false);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int pf = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) pf |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(this, 77, open, pf);

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(this, CH_GUARD) : new Notification.Builder(this);
            b.setSmallIcon(R.mipmap.ic_launcher);
            b.setContentTitle("闹钟已排");
            b.setContentText((text == null || text.isEmpty()) ? "到点会响铃" : text);
            b.setContentIntent(pi);
            b.setOngoing(true);
            b.setShowWhen(false);
            Notification n = b.build();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) {
            try { stopSelf(); } catch (Exception e2) { }
        }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
