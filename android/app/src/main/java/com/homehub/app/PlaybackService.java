package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 播放前台服务：让音乐在后台/锁屏时不被系统冻结或回收。
 * 通知内容由 MainActivity 构建并放到 sNotif，这里只负责 startForeground。
 */
public class PlaybackService extends Service {

    public static final int NOTIF_ID = 1001;
    public static Notification sNotif;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = sNotif;
            if (n == null) {
                if (Build.VERSION.SDK_INT >= 26) {
                    NotificationChannel ch = new NotificationChannel("hh_play", "播放控制", NotificationManager.IMPORTANCE_LOW);
                    ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
                    NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                    nm.createNotificationChannel(ch);
                }
                Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                        ? new Notification.Builder(this, "hh_play") : new Notification.Builder(this);
                b.setSmallIcon(R.mipmap.ic_launcher).setContentTitle("乐享生活").setContentText("正在播放");
                n = b.build();
            }
            sNotif = n;
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Exception e) { }
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }

    @Override
    public void onDestroy() {
        sNotif = null;
        super.onDestroy();
    }
}
