package com.homehub.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 全局闹钟响铃/震动控制器(单例)。
 * 用 USAGE_ALARM 持续循环播系统闹钟音 + 震动, 直到用户在 AlarmActivity 点关闭(或 120s 兜底自停)。
 * 由 LedgerReceiver 触发, AlarmActivity 关闭时调用 stop()。
 */
public final class AlarmRinger {
    private static MediaPlayer mp = null;
    private static Vibrator vib = null;
    private static Handler h = null;
    private static Runnable stopTask = null;
    private static final long AUTO_STOP_MS = 120_000L; // 兜底: 无人关闭则 60s 自停, 防无限响

    private AlarmRinger() {}

    public static synchronized void start(Context ctx, Uri alarmUri) {
        stop();
        if (ctx == null) return;
        try {
            if (alarmUri != null) {
                mp = new MediaPlayer();
                if (Build.VERSION.SDK_INT >= 21) {
                    mp.setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build());
                } else {
                    mp.setAudioStreamType(AudioManager.STREAM_ALARM);
                }
                mp.setDataSource(ctx, alarmUri);
                mp.setLooping(true);
                mp.setOnPreparedListener(MediaPlayer::start);
                mp.prepareAsync();
            }
        } catch (Throwable e) {
            releasePlayer();
        }

        try {
            Vibrator v = (Vibrator) ctx.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                vib = v;
                long[] pattern = {0, 700, 500, 700, 500, 700, 500};
                if (Build.VERSION.SDK_INT >= 26) {
                    vib.vibrate(VibrationEffect.createWaveform(pattern, 0)); // 0=重复
                } else {
                    vib.vibrate(pattern, 0);
                }
            }
        } catch (Throwable ignore) {}

        if (h == null) h = new Handler(Looper.getMainLooper());
        stopTask = AlarmRinger::stop;
        h.postDelayed(stopTask, AUTO_STOP_MS);
    }

    public static synchronized void stop() {
        if (stopTask != null && h != null) { h.removeCallbacks(stopTask); stopTask = null; }
        releasePlayer();
        if (vib != null) { try { vib.cancel(); } catch (Throwable ignore) {} vib = null; }
    }

    private static void releasePlayer() {
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignore) {}
            try { mp.release(); } catch (Throwable ignore) {}
            mp = null;
        }
    }
}
