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
 * 备忘/闹钟提醒：AlarmManager 触发的广播接收器。
 * 主路径 = 拉起 AlarmService（前台服务：循环响铃 + 震动 + 锁屏全屏通知），后台/锁屏必响；
 * 起不来时退回普通高优先级通知（兜底）。
 */
public class AlarmReceiver extends BroadcastReceiver {

    public static final String CH_ID = "hh_alarm";

    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            AlarmService.writeDiag(ctx, "recv", "action=" + (intent == null ? "null" : String.valueOf(intent.getAction()))
                    + " title=" + (intent == null ? "" : String.valueOf(intent.getStringExtra("title"))));
            if (intent != null && AlarmService.ACTION_STOP.equals(intent.getAction())) {
                try { ctx.startService(new Intent(ctx, AlarmService.class).setAction(AlarmService.ACTION_STOP)); } catch (Exception e) { }
                return;
            }
            String title = intent == null ? null : intent.getStringExtra("title");
            String body = intent == null ? null : intent.getStringExtra("body");
            int nid = intent == null ? 0 : intent.getIntExtra("id", 0);

            /* ① 主路径：前台响铃服务（不受通知权限限制，循环响铃） */
            try {
                Intent si = new Intent(ctx, AlarmService.class);
                si.putExtra("title", (title == null || title.isEmpty()) ? "备忘录提醒" : title);
                si.putExtra("body", body == null ? "" : body);
                si.putExtra("id", nid);
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(si);
                else ctx.startService(si);
                AlarmService.writeDiag(ctx, "recv", "startService=ok");
                return;
            } catch (Exception e) {
                AlarmService.writeDiag(ctx, "recv", "startService ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
            }

            /* ② 兜底：普通高优先级通知 */
            NotificationManager nm = (NotificationManager) ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            if (Build.VERSION.SDK_INT >= 26) {
                NotificationChannel ch = new NotificationChannel(CH_ID, "备忘闹钟", NotificationManager.IMPORTANCE_HIGH);
                ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                ch.enableVibration(true);
                ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                        new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                                .build());
                nm.createNotificationChannel(ch);
            }

            Intent open = new Intent(ctx, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            open.putExtra("alarm", true);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getActivity(ctx, nid, open, flags);

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                    ? new Notification.Builder(ctx, CH_ID) : new Notification.Builder(ctx);
            b.setSmallIcon(R.mipmap.ic_launcher);
            b.setContentTitle((title == null || title.isEmpty()) ? "备忘录提醒" : title);
            b.setContentText(body == null ? "" : body);
            b.setContentIntent(pi);
            b.setAutoCancel(true);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
            b.setCategory(Notification.CATEGORY_ALARM);
            if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_ALL);
            try { b.setFullScreenIntent(pi, true); } catch (Exception e) { }
            nm.notify(3000 + nid, b.build());
        } catch (Exception e) { }
    }
}
