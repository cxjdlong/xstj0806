package com.homehub.app;

import android.app.Notification;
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
            if (sNotif != null) {
                if (Build.VERSION.SDK_INT >= 29) {
                    startForeground(NOTIF_ID, sNotif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                } else {
                    startForeground(NOTIF_ID, sNotif);
                }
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
