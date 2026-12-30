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
import android.net.Uri;
import android.os.Build;

/**
 * 备忘/闹钟到点：循环响铃 + 震动 + 全屏闹钟页(锁屏也亮屏) + 状态栏通知。
 * 方案照搬记账 App(已在这台手机上验证可用)。
 */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String CH_ID = "hh_alarm";
    public static final String ACTION_STOP = "com.homehub.app.STOP_ALARM";
    /** 同一时刻 AlarmManager 与守护心跳会各触发一次 → 4 秒内重复广播只处理一次，避免响铃被重复 start 打断 */
    private static long lastFireAt = 0;

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            String action = intent == null ? null : intent.getAction();
            Diag.write(context, "recv", "action=" + action + " title=" + (intent == null ? "" : String.valueOf(intent.getStringExtra("title"))));
            if (ACTION_STOP.equals(action)) {
                AlarmRinger.stop();
                return;
            }
            synchronized (AlarmReceiver.class) {
                long now = System.currentTimeMillis();
                if (now - lastFireAt < 4000) {
                    Diag.write(context, "recv", "skip duplicate");
                    return;
                }
                lastFireAt = now;
            }
            String key = intent == null ? null : intent.getStringExtra("id");
            String title = intent == null ? null : intent.getStringExtra("title");
            String text = intent == null ? null : intent.getStringExtra("body");
            if (title == null || title.isEmpty()) title = "备忘录提醒";
            if (text == null) text = "";

            NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

            Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (alarmUri == null) alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);

            if (Build.VERSION.SDK_INT >= 26 && nm != null) {
                NotificationChannel ch = new NotificationChannel(CH_ID, "备忘闹钟", NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("备忘录/闹钟到点提醒");
                ch.enableLights(true);
                /* 通道静音(不双响): 声音由 AlarmRinger 循环播; 高优先级保证锁屏全屏/横幅 */
                try {
                    ch.setSound(null, new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                } catch (Throwable ignore) { }
                nm.createNotificationChannel(ch);
            }

            int notifyId = (key == null ? 0 : key.hashCode()) & 0x7fffffff;

            /* 1) 循环响铃 + 震动（独立于通知，后台/锁屏保证出声） */
            AlarmRinger.start(context.getApplicationContext(), alarmUri);
            Diag.write(context, "recv", "ringer=started uri=" + alarmUri);

            /* 2) 立即拉起全屏闹钟（锁屏/息屏也亮屏） */
            Intent full = new Intent(context, AlarmActivity.class);
            full.putExtra("key", key);
            full.putExtra("title", title);
            full.putExtra("text", text);
            full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try {
                context.startActivity(full);
                Diag.write(context, "recv", "activity=started");
            } catch (Throwable t) {
                Diag.write(context, "recv", "activity ERR " + t.getClass().getSimpleName());
            }

            /* 3) 状态栏通知（静音，fullScreenIntent 兜底拉起全屏闹钟） */
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(context, notifyId, full, flags);

            Intent stop = new Intent(context, AlarmReceiver.class);
            stop.setAction(ACTION_STOP);
            PendingIntent stopPi = PendingIntent.getBroadcast(context, notifyId + 31, stop, flags);

            Notification.Builder b;
            if (Build.VERSION.SDK_INT >= 26) b = new Notification.Builder(context, CH_ID);
            else b = new Notification.Builder(context).setDefaults(0);
            b.setSmallIcon(R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setAutoCancel(true)
                    .setContentIntent(pi)
                    .setDeleteIntent(stopPi);
            if (Build.VERSION.SDK_INT >= 21) b.setCategory(Notification.CATEGORY_ALARM);
            if (Build.VERSION.SDK_INT >= 16) b.setFullScreenIntent(pi, true);
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi).build());
            if (Build.VERSION.SDK_INT >= 24) {
                try { b.setTimeoutAfter(3600_000L); } catch (Throwable ignore) { }
            }
            if (nm != null) {
                try { nm.notify(notifyId, b.build()); } catch (SecurityException ignore) { }
            }
            Diag.write(context, "recv", "notify=done");
        } catch (Exception e) {
            Diag.write(context, "recv", "ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
        }
    }
}
