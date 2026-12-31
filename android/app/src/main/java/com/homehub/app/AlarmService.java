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
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 闹钟响铃前台服务（按 Flyme 适配方案）：
 * 收到精确闹钟广播后由 AlarmReceiver 拉起 → 前台通知(Flyme 对带通知的前台音频服务放行更宽)
 * + Partial WakeLock 保唤醒 + STREAM_ALARM 闹钟通道循环播放本地铃声 + 震动 + 全屏闹钟页，
 * 130 秒自动停 / 用户点「停止」或「知道了」立即停。不走网络。
 */
public class AlarmService extends Service {

    public static final String CH_RING = "hh_alarm_ring";
    public static final int NOTIF_ID = 4100;
    public static final String ACTION_STOP = "com.homehub.app.STOP_ALARM";
    private static final long RING_MS = 130_000L;

    private MediaPlayer mp;
    private ToneGenerator tone;
    private Runnable toneTask;
    private Vibrator vib;
    private AudioManager audioMgr;
    private AudioFocusRequest focusReq;
    private PowerManager.WakeLock wakeLock;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable stopper = new Runnable() { public void run() { stopSelf(); } };

    private static AudioAttributes attrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            String title = intent == null ? null : intent.getStringExtra("title");
            String body = intent == null ? null : intent.getStringExtra("body");
            String key = intent == null ? null : intent.getStringExtra("id");
            String kind = intent == null ? "" : intent.getStringExtra("kind");
            String tag = intent == null ? "" : intent.getStringExtra("tag");
            if (kind == null) kind = "";
            if (tag == null) tag = "";
            if (title == null || title.isEmpty()) title = "备忘录提醒";
            if (body == null) body = "";
            Diag.write(this, "svc", "start title=" + title + " key=" + key);

            Notification n = buildNotification(title, body, key, kind, tag);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTIF_ID, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NOTIF_ID, n);
            }
            Diag.write(this, "svc", "foreground=ok");

            startRing();
            handler.removeCallbacks(stopper);
            handler.postDelayed(stopper, RING_MS);

            /* 全屏闹钟页（锁屏也亮屏；个别 ROM 后台起 Activity 受限时由通知 fullScreenIntent 兜底） */
            Intent full = new Intent(this, AlarmActivity.class);
            full.putExtra("key", key);
            full.putExtra("title", title);
            full.putExtra("text", body);
            full.putExtra("kind", kind);
            full.putExtra("tag", tag);
            full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try { startActivity(full); Diag.write(this, "svc", "activity=started"); }
            catch (Throwable t) { Diag.write(this, "svc", "activity ERR " + t.getClass().getSimpleName()); }
        } catch (Exception e) {
            Diag.write(this, "svc", "ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
            try { stopSelf(); } catch (Exception e2) { }
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title, String body, String key, String kind, String tag) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_RING, "备忘闹钟", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("备忘录/闹钟到点提醒");
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.enableLights(true);
            ch.enableVibration(false);
            /* 通道静音：声音由服务内 MediaPlayer 播（防双响）；高优先级仍保证锁屏全屏/横幅 */
            try {
                ch.setSound(null, attrs());
            } catch (Throwable ignore) { }
            nm.createNotificationChannel(ch);
        }
        Intent full = new Intent(this, AlarmActivity.class);
        full.putExtra("key", key);
        full.putExtra("title", title);
        full.putExtra("text", body);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int pflags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) pflags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 11, full, pflags);

        /* 关闭：走 AlarmReceiver（会停铃 + 限行当日关闭标记 + 从待响列表移除） */
        Intent stop = new Intent(this, AlarmReceiver.class);
        stop.setAction(ACTION_STOP);
        stop.putExtra("id", key); stop.putExtra("kind", kind); stop.putExtra("tag", tag);
        PendingIntent stopPi = PendingIntent.getBroadcast(this, 23, stop, pflags);
        PendingIntent snoozePi = null;
        if ("traffic".equals(kind)) {
            Intent sn = new Intent(this, AlarmReceiver.class);
            sn.setAction(AlarmReceiver.ACTION_SNOOZE);
            sn.putExtra("id", key); sn.putExtra("kind", kind); sn.putExtra("tag", tag);
            snoozePi = PendingIntent.getBroadcast(this, 29, sn, pflags);
        }

        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CH_RING) : new Notification.Builder(this);
        b.setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(body)
                .setContentIntent(pi)
                .setDeleteIntent(stopPi)
                .setAutoCancel(true)
                .setOngoing(true)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setCategory(Notification.CATEGORY_ALARM);
        if (Build.VERSION.SDK_INT >= 16) b.setFullScreenIntent(pi, true);
        if (snoozePi != null) {
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_recent_history, "1小时后再提醒", snoozePi).build());
        }
        b.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel, "关闭", stopPi).build());
        return b.build();
    }

    private void startRing() {
        /* Partial WakeLock：熄屏/待机也能响完 */
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homehub:alarmring");
                wakeLock.acquire(RING_MS + 5000);
                Diag.write(this, "svc", "wakelock=ok");
            }
        } catch (Throwable e) { Diag.write(this, "svc", "wakelock ERR " + e); }

        /* 音量/焦点 */
        try {
            audioMgr = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioMgr != null) {
                int max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                int cur = audioMgr.getStreamVolume(AudioManager.STREAM_ALARM);
                if (max > 0 && cur < Math.ceil(max * 0.6)) {
                    int target = Math.max(1, (int) Math.round(max * 0.8));
                    audioMgr.setStreamVolume(AudioManager.STREAM_ALARM, target, 0);
                    Diag.write(this, "svc", "vol raised " + cur + "->" + target + "/" + max);
                } else {
                    Diag.write(this, "svc", "vol=" + cur + "/" + max);
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(attrs()).build();
                    audioMgr.requestAudioFocus(focusReq);
                } else {
                    audioMgr.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                }
            }
        } catch (Throwable e) { Diag.write(this, "svc", "audio ERR " + e); }

        /* 铃声：系统默认闹铃 → 系统来电铃声 → 内置 alarm.wav（出错才逐级退，正常就用系统默认） */
        playNext(0);
        /* 震动 */
        try {
            vib = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vib != null && vib.hasVibrator()) {
                long[] pattern = {0, 700, 500, 700, 500, 700, 500};
                if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createWaveform(pattern, 0));
                else vib.vibrate(pattern, 0);
                Diag.write(this, "svc", "vib=on");
            }
        } catch (Throwable e) { Diag.write(this, "svc", "vib ERR " + e); }
    }

    private Uri[] candidates() {
        return new Uri[]{
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
                Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.alarm)
        };
    }

    /** 按候选顺序播放：MediaPlayer 出错（onError）才退到下一档 */
    private void playNext(int idx) {
        Uri[] list = candidates();
        if (idx >= list.length) {
            startTone();
            return;
        }
        Uri uri = list[idx];
        if (uri == null) { playNext(idx + 1); return; }
        try {
            Diag.write(this, "svc", "try " + idx + " " + uri);
            MediaPlayer p = new MediaPlayer();
            if (Build.VERSION.SDK_INT >= 21) p.setAudioAttributes(attrs());
            else p.setAudioStreamType(AudioManager.STREAM_ALARM);
            p.setDataSource(this, uri);
            p.setLooping(true);
            final int nextIdx = idx + 1;
            p.setOnPreparedListener(m -> {
                try { m.start(); Diag.write(this, "svc", "playing " + uri); }
                catch (Throwable e) { playNext(nextIdx); }
            });
            p.setOnErrorListener((m, what, extra) -> {
                Diag.write(this, "svc", "player error " + what + "/" + extra + " " + uri);
                try { m.stop(); m.release(); } catch (Throwable ignore) { }
                if (mp == m) mp = null;
                playNext(nextIdx);
                return true;
            });
            p.prepareAsync();
            mp = p;
        } catch (Throwable e) {
            Diag.write(this, "svc", "prepare ERR " + e + " uri=" + uri);
            playNext(idx + 1);
        }
    }

    private void startTone() {
        try {
            tone = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
            toneTask = new Runnable() { public void run() {
                try { if (tone != null) tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800); } catch (Throwable ignore) { }
                try { handler.postDelayed(this, 1000); } catch (Throwable ignore) { }
            }};
            handler.post(toneTask);
            Diag.write(this, "svc", "sound=toneGenerator");
        } catch (Throwable e) { Diag.write(this, "svc", "tone ERR " + e); }
    }

    private void stopRing() {
        try { handler.removeCallbacks(stopper); } catch (Throwable ignore) { }
        try { if (toneTask != null) handler.removeCallbacks(toneTask); } catch (Throwable ignore) { }
        try { if (tone != null) { tone.stopTone(); tone.release(); } } catch (Throwable ignore) { }
        tone = null; toneTask = null;
        try { if (mp != null) { mp.stop(); mp.release(); } } catch (Throwable ignore) { }
        mp = null;
        try { if (vib != null) vib.cancel(); } catch (Throwable ignore) { }
        vib = null;
        try {
            if (audioMgr != null) {
                if (Build.VERSION.SDK_INT >= 26 && focusReq != null) audioMgr.abandonAudioFocusRequest(focusReq);
                else audioMgr.abandonAudioFocus(null);
            }
        } catch (Throwable ignore) { }
        focusReq = null;
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Throwable ignore) { }
        wakeLock = null;
    }

    @Override
    public void onDestroy() {
        stopRing();
        try {
            if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE);
            else stopForeground(true);
        } catch (Throwable ignore) { }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
