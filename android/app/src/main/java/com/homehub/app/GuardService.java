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
 * 闹钟守护前台服务（辅助，不作为依赖）：有待提醒闹钟时显示常驻通知、让进程不被过早回收。
 * 到点触发完全交给 AlarmManager 精确闹钟，不用 Handler/Timer 定时。
 */
public class GuardService extends Service {

    public static final String CH_GUARD = "hh_alarm_guard";
    public static final int NOTIF_ID = 4200;

    private android.os.PowerManager.WakeLock guardLock;

    private void holdWake() {
        try {
            if (guardLock == null) {
                android.os.PowerManager pm = (android.os.PowerManager) getSystemService(Context.POWER_SERVICE);
                if (pm != null) {
                    guardLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "homehub:guard");
                    guardLock.setReferenceCounted(false);
                }
            }
            if (guardLock != null) guardLock.acquire(15 * 60 * 1000L);   /* 短持唤醒锁：避免熄屏后被立刻冻结 */
        } catch (Exception e) { }
    }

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
            holdWake();
        } catch (Exception e) {
            try { stopSelf(); } catch (Exception e2) { }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        try { if (guardLock != null && guardLock.isHeld()) guardLock.release(); } catch (Exception e) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
