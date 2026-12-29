package com.ledger.app;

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

/** 到点提醒: 启动全屏闹钟(锁屏也亮屏弹时间+内容) + 循环响铃/震动 + 状态栏通知。 */
public class LedgerReceiver extends BroadcastReceiver {

    private static final String CH_ID = "ledger_alarm";

    @Override
    public void onReceive(Context context, Intent intent) {
        String key = intent.getStringExtra("key");
        String title = intent.getStringExtra("title");
        String text = intent.getStringExtra("text");
        if (title == null) title = "账本提醒";
        if (text == null) text = "";

        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);

        // 默认闹钟音作为提醒音(找不到退回默认通知音)
        Uri alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
        if (alarmUri == null) alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION);

        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_ID, "记账提醒", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("到点的备忘、保险/年检/限号等提醒");
            ch.setBypassDnd(false);
            ch.enableLights(true);
            // 通道静音(不双响): 声音统一由 AlarmRinger 循环播放; 高优先级仍保证锁屏全屏/横幅
            try {
                ch.setSound(null, new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build());
            } catch (Throwable ignore) { /* 个别 ROM 不允许 null, 则退回默认(仍有响铃兜底) */ }
            nm.createNotificationChannel(ch);
        }

        int notifyId = (key == null ? 0 : key.hashCode()) & 0x7fffffff;

        // 1) 循环响铃 + 震动(独立于通知投递, 后台/锁屏也保证出声)
        AlarmRinger.start(context.getApplicationContext(), alarmUri);

        // 2) 立即拉起全屏闹钟(锁屏/息屏也能亮屏显示时间与内容)
        Intent full = new Intent(context, AlarmActivity.class);
        full.putExtra("key", key);
        full.putExtra("title", title);
        full.putExtra("text", text);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        try {
            context.startActivity(full);
        } catch (Throwable ignore) {
            // 个别 ROM 后台启动受限: 由下方 fullScreenIntent 通知兜底(高优先级同样全屏显示)
        }

        // 3) 状态栏通知(静音, 避免与响铃重复出声); contentIntent/fullScreenIntent 均指向全屏闹钟
        PendingIntent pi = buildPi(context, full, notifyId);

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(context, CH_ID);   // 声音由静音通道+AlarmRinger 控制, 不双响
        } else {
            b = new Notification.Builder(context).setDefaults(0);
        }
        b.setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setAutoCancel(true)
                .setContentIntent(pi);
        if (Build.VERSION.SDK_INT >= 21) b.setCategory(Notification.CATEGORY_REMINDER);
        // 锁屏/息屏以全屏方式打扰(USE_FULL_SCREEN_INTENT 已声明)
        if (Build.VERSION.SDK_INT >= 16) b.setFullScreenIntent(pi, true);
        if (Build.VERSION.SDK_INT >= 24) {
            try { b.setTimeoutAfter(3600_000L); } catch (Throwable ignore) {}
        }

        try {
            nm.notify(notifyId, b.build());
        } catch (SecurityException ignore) { /* 通知权限被拒: 响铃/全屏闹钟已由上面保证 */ }
    }

    private PendingIntent buildPi(Context context, Intent full, int notifyId) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(context, notifyId, full, flags);
    }
}
