package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.RingtoneManager;
import android.os.Build;

/**
 * 到点广播接收器（轻量，不做耗时操作）：
 * 校验后立刻拉响铃前台服务 AlarmService（前台通知+WakeLock+本地铃声+全屏闹钟页）。
 */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String CH_FALLBACK = "hh_alarm";
    public static final String ACTION_SNOOZE = "com.homehub.app.SNOOZE_ALARM";
    /** AlarmManager 与少量重复源可能几乎同时触发 → 4 秒内重复广播只处理一次 */
    private static long lastFireAt = 0;

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? null : intent.getAction();
            Diag.write(context, "recv", "action=" + action + " title=" + (intent == null ? "" : String.valueOf(intent.getStringExtra("title"))));
            String kind = intent == null ? null : intent.getStringExtra("kind");
            String tag = intent == null ? null : intent.getStringExtra("tag");
            String key = intent == null ? null : intent.getStringExtra("id");

            if (AlarmService.ACTION_STOP.equals(action)) {
                try { context.startService(new Intent(context, AlarmService.class).setAction(AlarmService.ACTION_STOP)); } catch (Exception e) { }
                /* 限行「当日」提醒点关闭 = 今日关闭（当次而已：次日恢复正常），并把它从待响列表移除 */
                if ("traffic".equals(kind)) {
                    if ("day".equals(tag)) {
                        java.text.SimpleDateFormat f = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA);
                        context.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE)
                                .edit().putString("traffic_off_date", f.format(new java.util.Date())).apply();
                    }
                    if (key != null) AlarmScheduler.removeOne(context, key);
                }
                return;
            }
            if (ACTION_SNOOZE.equals(action)) {
                try { context.startService(new Intent(context, AlarmService.class).setAction(AlarmService.ACTION_STOP)); } catch (Exception e) { }
                if (key != null) AlarmScheduler.snooze(context, key, 60);
                Diag.write(context, "recv", "snooze 60min id=" + key);
                return;
            }
            String title = intent == null ? null : intent.getStringExtra("title");
            String body = intent == null ? null : intent.getStringExtra("body");
            if (title == null || title.isEmpty()) title = "备忘录提醒";
            if (body == null) body = "";

            /* 校验时间：比预定时间早 60 秒以上的广播视为误触发，直接忽略 */
            try {
                if (key != null) {
                    android.content.SharedPreferences sp = context.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
                    String js = sp.getString(AlarmScheduler.KEY_JSON, "");
                    if (js != null && !js.isEmpty()) {
                        org.json.JSONArray arr = new org.json.JSONArray(js);
                        for (int k = 0; k < arr.length(); k++) {
                            org.json.JSONObject o = arr.getJSONObject(k);
                            if (key.equals(o.optString("id"))) {
                                long at = o.optLong("at", 0);
                                if (at > 0 && System.currentTimeMillis() < at - 60000) {
                                    Diag.write(context, "recv", "too early, skip");
                                    return;
                                }
                                break;
                            }
                        }
                    }
                }
            } catch (Exception e) { }

            synchronized (AlarmReceiver.class) {
                long now = System.currentTimeMillis();
                if (now - lastFireAt < 4000) { Diag.write(context, "recv", "skip duplicate"); return; }
                lastFireAt = now;
            }

            /* 主路径：前台响铃服务（Flyme 对带通知的前台音频服务放行更宽） */
            try {
                Intent si = new Intent(context, AlarmService.class);
                si.putExtra("title", title);
                si.putExtra("body", body);
                si.putExtra("id", key);
                si.putExtra("kind", kind == null ? "" : kind);
                si.putExtra("tag", tag == null ? "" : tag);
                if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(si);
                else context.startService(si);
                Diag.write(context, "recv", "service=started");
                return;
            } catch (Exception e) {
                Diag.write(context, "recv", "service ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
            }

            /* 兜底：普通高优先级通知（服务起不来时至少通知到） */
            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH_FALLBACK, "备忘闹钟", NotificationManager.IMPORTANCE_HIGH);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                        new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
                nm.createNotificationChannel(ch);
            }
            Intent full = new Intent(context, AlarmActivity.class);
            full.putExtra("key", key); full.putExtra("title", title); full.putExtra("text", body);
            full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int pf = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) pf |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, 5, full, pf);
            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(context, CH_FALLBACK) : new Notification.Builder(context);
            b.setSmallIcon(R.mipmap.ic_launcher).setContentTitle(title).setContentText(body)
                    .setAutoCancel(true).setContentIntent(pi).setCategory(Notification.CATEGORY_ALARM);
            if (Build.VERSION.SDK_INT >= 16) b.setFullScreenIntent(pi, true);
            if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_ALL);
            nm.notify((key == null ? 0 : key.hashCode() & 0x7fffffff), b.build());
            Diag.write(context, "recv", "fallback notify");
        } catch (Exception e) {
            Diag.write(context, "recv", "ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
        }
    }
}
