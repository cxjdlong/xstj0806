package com.homehub.app;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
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
 * 闹钟响铃前台服务：到点循环播放闹铃（系统闹铃 → 系统铃声 → App 内置音，逐级兜底）
 * + 震动 + 亮屏全屏通知，最长 120 秒或用户点「停止」。
 * 放前台服务是为了「App 在后台/锁屏也一定响」：通知可能被通知权限拦掉，前台服务不受影响。
 * 每次跑完把结果写到 prefs 的 alarm_diag，供 memo.html 上报服务器排查。
 */
public class AlarmService extends Service {

    public static final String CH_RING = "hh_alarm_ring";
    public static final String CH_SOUND = "hh_alarm";   /* 兜底：带系统铃声的通知通道 */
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

    public static void writeDiag(Context ctx, String tag, String msg) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("homehub_prefs", Context.MODE_PRIVATE);
            String prev = sp.getString("alarm_diag", "");
            String rec = "[" + new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date())
                    + "] " + tag + ": " + msg;
            String all = prev.isEmpty() ? rec : (rec + "\n" + prev);
            if (all.length() > 3000) all = all.substring(0, 3000);
            sp.edit().putString("alarm_diag", all).apply();
        } catch (Exception e) { }
        /* 同步上报服务器（原生侧直传，页面没开也能看到） */
        try {
            final Context c = ctx.getApplicationContext();
            final String ev = tag, ms = msg;
            new Thread(new Runnable() { public void run() { NetLog.post(c, "native:" + ev, ms); } }).start();
        } catch (Exception e) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        StringBuilder d = new StringBuilder();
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
            try { stopRing(); } catch (Exception e) { }   /* 重复触发时先停旧铃声，避免叠音 */
            d.append("fg=ok ");
            startRing(d);
            handler.removeCallbacks(stopper);
            handler.postDelayed(stopper, RING_MS);
        } catch (Exception e) {
            d.append("ERR=").append(e.getClass().getSimpleName()).append(":").append(e.getMessage()).append(" ");
            try { stopSelf(); } catch (Exception e2) { }
        } finally {
            writeDiag(this, "ring", d.toString());
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title, String body, int nid) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm != null) {
            NotificationChannel ch = new NotificationChannel(CH_RING, "闹钟响铃", NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.enableVibration(false);
            ch.setSound(null, null);   /* 铃声由 MediaPlayer 播，避免通知声 + 铃声双响 */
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

    private void startRing(StringBuilder d) {
        /* 保持 CPU 醒着（锁屏/熄屏也响完） */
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

        /* 闹钟音量若被调到 0，先顶上来（不然怎么播都听不见） */
        try {
            audioMgr = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (audioMgr != null) {
                int max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                int cur = audioMgr.getStreamVolume(AudioManager.STREAM_ALARM);
                d.append("vol=").append(cur).append("/").append(max).append(" ");
                if (cur == 0 && max > 0) {
                    audioMgr.setStreamVolume(AudioManager.STREAM_ALARM, Math.max(1, (int) Math.round(max * 0.8)), 0);
                    d.append("volRaised ");
                }
                if (Build.VERSION.SDK_INT >= 26) {
                    focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                            .setAudioAttributes(attrs).build();
                    audioMgr.requestAudioFocus(focusReq);
                } else {
                    audioMgr.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                }
            }
        } catch (Exception e) { d.append("audioErr=").append(e.getMessage()).append(" "); }

        /* 铃声逐级兜底：系统闹铃 → 系统铃声 → App 内置 alarm.wav */
        String played = "none";
        try { if (playUri(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM), attrs)) played = "alarm"; } catch (Exception e) { }
        if ("none".equals(played)) {
            try { if (playUri(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), attrs)) played = "ringtone"; } catch (Exception e) { }
        }
        if ("none".equals(played)) {
            try { if (playUri(Uri.parse("android.resource://" + getPackageName() + "/" + R.raw.alarm), attrs)) played = "raw"; } catch (Exception e) { }
        }
        d.append("sound=").append(played).append(" ");

        /* 最后兜底：带系统声音的通知通道（MediaPlayer 全挂也能响） */
        if ("none".equals(played)) {
            try { postSoundNotification(d); } catch (Exception e) { d.append("postErr=").append(e.getMessage()).append(" "); }
        }

        try {
            vibrator = (Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (vibrator != null && vibrator.hasVibrator()) {
                long[] pat = new long[]{0, 600, 400, 600, 400};
                if (Build.VERSION.SDK_INT >= 26) vibrator.vibrate(VibrationEffect.createWaveform(pat, 0));
                else vibrator.vibrate(pat, 0);
                d.append("vib=on");
            } else {
                d.append("vib=no");
            }
        } catch (Exception e) { d.append("vibErr=").append(e.getMessage()); }
    }

    private boolean playUri(Uri uri, AudioAttributes attrs) {
        if (uri == null) return false;
        try {
            MediaPlayer mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            mp.setDataSource(this, uri);
            mp.setLooping(true);
            mp.prepare();
            mp.start();
            player = mp;
            return mp.isPlaying();
        } catch (Exception e) {
            writeDiag(this, "playUri", String.valueOf(uri) + " → " + e.getClass().getSimpleName() + ":" + e.getMessage());
            try { if (player != null) player.release(); } catch (Exception e2) { }
            player = null;
            return false;
        }
    }

    /** 兜底：用带系统闹铃声音的通知通道直接弹一条（不依赖 MediaPlayer） */
    private void postSoundNotification(StringBuilder d) {
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_SOUND, "备忘闹钟", NotificationManager.IMPORTANCE_HIGH);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.enableVibration(true);
            ch.setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                    new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
            nm.createNotificationChannel(ch);
        }
        Notification.Builder b = (Build.VERSION.SDK_INT >= 26)
                ? new Notification.Builder(this, CH_SOUND) : new Notification.Builder(this);
        b.setSmallIcon(R.mipmap.ic_launcher);
        b.setContentTitle("备忘录提醒");
        b.setContentText("闹钟响铃（兜底通知）");
        if (Build.VERSION.SDK_INT < 26) b.setDefaults(Notification.DEFAULT_ALL);
        nm.notify(NOTIF_ID + 1, b.build());
        d.append("fallbackNotif ");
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
