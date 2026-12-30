package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 闹钟响铃前台服务：到点循环播放系统闹铃（USAGE_ALARM）+ 震动 + 亮屏通知，最长 120 秒或用户点「停止」。
 * 放在前台服务里是为了「App 在后台/锁屏也一定响」：通知可能被通知权限拦掉，前台服务不受影响。
 */
public class AlarmService extends Service {

    public static final String CH_RING = "hh_alarm_ring";
    public static final int NOTIF_ID = 4100;
    public static final String ACTION_STOP = "com.homehub.app.STOP_ALARM";
    private static final long RING_MS = 120000L;

    private MediaPlayer player;
    private Vibrator vibrator;
    private AudioManager audioMgr;
    private AudioFocusRequest focusReq;
    private PowerManager.WakeLock wakeLock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable stopper = new Runnable() { public void run() { stopSelf(); } };

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            if (intent != null && ACTION_STOP.equals(intent.getAction())) {
                stopSelf();
                return START_NOT_STICKY;
            }
            String title = intent == null ? null : intent.getStringExtra("title");
            String body = intent == null ? null : intent.getStringExtra("body");
            int nid = intent == null ? 0 : intent.getIntExtra("id", 0);
            if (title == null || title.isEmpty()) title = "备忘录提醒";

            Notification n = buildNotification(title, body == null ? "" : body, nid);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }

            startRing();
            handler.removeCallbacks(stopper);
            handler.postDelayed(stopper, RING_MS);
        } catch (Exception e) {
            try { stopSelf(); } catch (Exception e2) { }
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title, String body, int nid) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_RING, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.enableVibration(false);
            ch.setSound(null, null);   /* 铃声由 MediaPlayer 循环播，避免通知声 + 铃声双响 */
            ch.setBypassDnd(false);
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        open.putExtra("alarm", true);
        int pflags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) pflags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, nid + 11, open, pflags);

        Intent stop = new Intent(this, AlarmService.class);
        stop.setAction(ACTION_STOP);
        PendingIntent stopPi = PendingIntent.getService(this, nid + 23, stop, pflags);

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CH_RING) : new Notification.Builder(this);
        b.setSmallIcon(R.mipmap.ic_launcher);
        b.setContentTitle(title);
        b.setContentText(body);
        b.setContentIntent(pi);
        b.setDeleteIntent(stopPi);
        b.setAutoCancel(true);
        b.setOngoing(true);
        b.setCategory(Notification.CATEGORY_ALARM);
        b.setVisibility(Notification.VISIBILITY_PUBLIC);
        try { b.setFullScreenIntent(pi, true); } catch (Exception e) { }
        b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "停止", stopPi).build());
        return b.build();
    }

    private void startRing() {
        /* 保持 CPU 醒着（锁屏后延时/熄屏也能响完） */
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homehub:alarm");
                wakeLock.acquire(RING_MS + 5000);
            }
        } catch (Exception e) { }

        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();

        /* 闹钟优先：把正在放的音乐压低（MAY_DUCK），不打断 App 内的播放状态 */
        try {
            audioMgr = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioMgr != null) {
                if (Build.VERSION.SDK_INT >= 26) {
                    focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                            .setAudioAttributes(attrs).build();
                    audioMgr.requestAudioFocus(focusReq);
                } else if (Build.VERSION.SDK_INT >= 21) {
                    audioMgr.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                }
            }
        } catch (Exception e) { }

        try {
            Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            if (uri == null) uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (uri == null) uri = android.provider.Settings.System.DEFAULT_NOTIFICATION_URI;
            player = new MediaPlayer();
            player.setAudioAttributes(attrs);
            player.setDataSource(this, uri);
            player.setLooping(true);
            player.prepare();
            player.start();
        } catch (Exception e) {
            try {
                Uri uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
                if (uri != null) {
                    player = new MediaPlayer();
                    player.setAudioAttributes(attrs);
                    player.setDataSource(this, uri);
                    player.setLooping(true);
                    player.prepare();
                    player.start();
                }
            } catch (Exception e2) { }
        }

        try {
            if (Build.VERSION.SDK_INT >= 26) vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                long[] pat = new long[]{0, 600, 400, 600, 400};
                if (Build.VERSION.SDK_INT >= 26) {
                    vibrator.vibrate(VibrationEffect.createWaveform(pat, 0));
                } else {
                    vibrator.vibrate(pat, 0);
                }
            }
        } catch (Exception e) { }
    }

    private void stopRing() {
        try { handler.removeCallbacks(stopper); } catch (Exception e) { }
        try { if (player != null) { player.stop(); player.release(); } } catch (Exception e) { }
        player = null;
        try { if (vibrator != null) vibrator.cancel(); } catch (Exception e) { }
        try {
            if (audioMgr != null) {
                if (Build.VERSION.SDK_INT >= 26 && focusReq != null) audioMgr.abandonAudioFocusRequest(focusReq);
                else audioMgr.abandonAudioFocus(null);
            }
        } catch (Exception e) { }
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception e) { }
        wakeLock = null;
    }

    @Override
    public void onDestroy() {
        stopRing();
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (Exception e) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
