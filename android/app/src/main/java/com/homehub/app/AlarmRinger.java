package com.homehub.app;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.RingtoneManager;
import android.media.ToneGenerator;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;

/**
 * 闹钟响铃/震动单例（参照记账 App，但补齐：音量抬升 + 音频焦点抢占 + 系统铃声失败退回自带 alarm.wav + ToneGenerator 兜底 + 每步日志）。
 * 到点循环播放，直到「知道了」/停止，或 120s 自动停。
 */
public final class AlarmRinger {
    private static MediaPlayer mp = null;
    private static ToneGenerator tone = null;
    private static Vibrator vib = null;
    private static Handler h = null;
    private static Runnable stopTask = null;
    private static Runnable toneTask = null;
    private static AudioManager audioMgr = null;
    private static AudioFocusRequest focusReq = null;
    private static final long AUTO_STOP_MS = 120_000L;

    private AlarmRinger() {}

    private static AudioAttributes attrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build();
    }

    public static synchronized void start(Context ctx, Uri alarmUri) {
        try { stop(); } catch (Throwable ignore) {}
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        Diag.write(app, "ringer", "start uri=" + alarmUri);

        /* 1) 闹钟音量为 0/太低 → 抬到 80%（视频/音乐场景也能听见） */
        try {
            audioMgr = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (audioMgr != null) {
                int max = audioMgr.getStreamMaxVolume(AudioManager.STREAM_ALARM);
                int cur = audioMgr.getStreamVolume(AudioManager.STREAM_ALARM);
                if (max > 0 && cur < Math.ceil(max * 0.6)) {
                    int target = Math.max(1, (int) Math.round(max * 0.8));
                    audioMgr.setStreamVolume(AudioManager.STREAM_ALARM, target, 0);
                    Diag.write(app, "ringer", "vol raised " + cur + "->" + target + "/" + max);
                } else {
                    Diag.write(app, "ringer", "vol=" + cur + "/" + max);
                }
                /* 2) 抢音频焦点：GAIN_TRANSIENT（不是 duck）——正在放歌/看剧会被暂停，铃声独占 */
                if (Build.VERSION.SDK_INT >= 26) {
                    focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                            .setAudioAttributes(attrs()).build();
                    audioMgr.requestAudioFocus(focusReq);
                } else {
                    audioMgr.requestAudioFocus(null, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
                }
            }
        } catch (Throwable e) { Diag.write(app, "ringer", "audio ERR " + e); }

        /* 3) 播放：内置 alarm.wav（必定有声音，MEIZU 的系统 alarm_alert 可能是空文件）→ 系统闹铃 → 系统铃声 */
        boolean ok = false;
        try {
            Uri raw = Uri.parse("android.resource://" + app.getPackageName() + "/" + R.raw.alarm);
            ok = startPlayer(app, raw);
            Diag.write(app, "ringer", "try builtin=" + ok);
        } catch (Throwable e) { Diag.write(app, "ringer", "builtin uri ERR " + e); }
        if (!ok) ok = startPlayer(app, alarmUri);
        if (!ok) {
            Uri ring = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE);
            if (ring != null) ok = startPlayer(app, ring);
        }
        if (!ok) {
            /* 4) 最后兜底：ToneGenerator 循环哔声（不经 MediaPlayer） */
            try {
                tone = new ToneGenerator(AudioManager.STREAM_ALARM, ToneGenerator.MAX_VOLUME);
                if (h == null) h = new Handler(Looper.getMainLooper());
                toneTask = new Runnable() {
                    public void run() {
                        try { if (tone != null) tone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800); } catch (Throwable ignore) {}
                        try { if (h != null) h.postDelayed(this, 1000); } catch (Throwable ignore) {}
                    }
                };
                h.post(toneTask);
                Diag.write(app, "ringer", "fallback=ToneGenerator");
            } catch (Throwable e) { Diag.write(app, "ringer", "tone ERR " + e); }
        }
        Diag.write(app, "ringer", "player=" + (ok ? "started" : "failed"));

        /* 5) 震动 */
        try {
            Vibrator v = (Vibrator) app.getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null && v.hasVibrator()) {
                vib = v;
                long[] pattern = {0, 700, 500, 700, 500, 700, 500};
                if (Build.VERSION.SDK_INT >= 26) vib.vibrate(VibrationEffect.createWaveform(pattern, 0));
                else vib.vibrate(pattern, 0);
                Diag.write(app, "ringer", "vib=on");
            }
        } catch (Throwable e) { Diag.write(app, "ringer", "vib ERR " + e); }

        if (h == null) h = new Handler(Looper.getMainLooper());
        stopTask = AlarmRinger::stop;
        h.postDelayed(stopTask, AUTO_STOP_MS);
    }

    private static boolean startPlayer(final Context ctx, Uri uri) {
        if (uri == null) return false;
        try {
            final String tag = uri.toString();
            MediaPlayer p = new MediaPlayer();
            p.setAudioAttributes(attrs());
            p.setDataSource(ctx, uri);
            p.setLooping(true);
            p.setOnPreparedListener(m -> {
                try { m.start(); Diag.write(ctx, "ringer", "playing " + tag); }
                catch (Throwable e) { Diag.write(ctx, "ringer", "start ERR " + e); }
            });
            p.setOnErrorListener((m, what, extra) -> {
                Diag.write(ctx, "ringer", "player error " + what + "/" + extra + " " + tag);
                releasePlayer();
                return true;
            });
            p.prepareAsync();
            mp = p;
            return true;
        } catch (Throwable e) {
            Diag.write(ctx, "ringer", "prepare ERR " + e + " uri=" + uri);
            releasePlayer();
            return false;
        }
    }

    public static synchronized void stop() {
        if (stopTask != null && h != null) { try { h.removeCallbacks(stopTask); } catch (Throwable ignore) {} stopTask = null; }
        if (toneTask != null && h != null) { try { h.removeCallbacks(toneTask); } catch (Throwable ignore) {} toneTask = null; }
        if (tone != null) { try { tone.stopTone(); tone.release(); } catch (Throwable ignore) {} tone = null; }
        releasePlayer();
        if (vib != null) { try { vib.cancel(); } catch (Throwable ignore) {} vib = null; }
        try {
            if (audioMgr != null) {
                if (Build.VERSION.SDK_INT >= 26 && focusReq != null) audioMgr.abandonAudioFocusRequest(focusReq);
                else audioMgr.abandonAudioFocus(null);
            }
        } catch (Throwable ignore) {}
        focusReq = null;
    }

    private static void releasePlayer() {
        if (mp != null) {
            try { mp.stop(); } catch (Throwable ignore) {}
            try { mp.release(); } catch (Throwable ignore) {}
            mp = null;
        }
    }
}
