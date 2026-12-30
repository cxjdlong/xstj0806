package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

/**
 * 闹钟守护前台服务：
 * 1) 有待提醒闹钟时让进程常驻（前台通知），防魅族/小米锁屏杀 App 把 AlarmManager 闹钟清掉；
 * 2) 内含 5 秒心跳的到点检查（与 AlarmManager 双保险）：即使系统没把广播送进来，
 *    只要进程还活着就在这里兜底触发响铃。
 * 没有待提醒闹钟时自动停止。
 */
public class GuardService extends Service {

    public static final String CH_GUARD = "hh_alarm_guard";
    public static final int NOTIF_ID = 4200;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean loopStarted = false;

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
            if (guardLock != null) guardLock.acquire(10 * 60 * 1000L);   /* 每次心跳续 10 分钟，熄屏也不让心跳停 */
        } catch (Exception e) { }
    }

    private long lastTickAt = 0;

    private final Runnable tick = new Runnable() {
        public void run() {
            long nowMs = System.currentTimeMillis();
            if (lastTickAt > 0 && nowMs - lastTickAt > 15000) {
                /* 心跳断档 = 系统把进程冻结/挂起了（魅族后台管理没放行时会这样），到点就不会响 */
                Diag.write(GuardService.this, "guard", "heartbeat gap " + ((nowMs - lastTickAt) / 1000) + "s (被系统冻结)");
            }
            lastTickAt = nowMs;
            holdWake();
            try { checkDue(); } catch (Exception e) { }
            try {
                handler.postDelayed(this, 5000);
            } catch (Exception e) { }
        }
    };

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

    private void checkDue() {
        SharedPreferences sp = getSharedPreferences(AlarmScheduler.PREFS, MODE_PRIVATE);
        String json = sp.getString(AlarmScheduler.KEY_JSON, "");
        if (json == null || json.isEmpty()) return;
        org.json.JSONArray arr;
        try { arr = new org.json.JSONArray(json); } catch (Exception e) { return; }
        long now = System.currentTimeMillis();
        org.json.JSONArray rest = new org.json.JSONArray();
        boolean fired = false;
        StringBuilder firedIds = new StringBuilder();
        for (int k = 0; k < arr.length(); k++) {
            try {
                org.json.JSONObject o = arr.getJSONObject(k);
                long at = o.optLong("at", 0);
                if (at > 0 && at <= now) {
                    String id = o.optString("id", String.valueOf(k));
                    Intent si = new Intent(this, AlarmReceiver.class);
                    si.putExtra("title", o.optString("title", "备忘录提醒"));
                    si.putExtra("body", o.optString("body", ""));
                    si.putExtra("id", id);
                    try { sendBroadcast(si); } catch (Exception e) { }
                    fired = true;
                    firedIds.append(id).append(",");
                } else {
                    rest.put(o);
                }
            } catch (Exception e) { }
        }
        if (fired) {
            sp.edit().putString(AlarmScheduler.KEY_JSON, rest.toString()).apply();
            Diag.write(this, "guard", "guard-fire " + firedIds);
        }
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
            if (!loopStarted) {
                loopStarted = true;
                handler.post(tick);
            }
        } catch (Exception e) {
            try { stopSelf(); } catch (Exception e2) { }
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        try { handler.removeCallbacks(tick); } catch (Exception e) { }
        try { if (guardLock != null && guardLock.isHeld()) guardLock.release(); } catch (Exception e) { }
        loopStarted = false;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
