package com.ledger.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

/**
 * 前端 LedgerBridge：注册/取消原生闹钟通知。
 * 用 setExactAndAllowWhileIdle 保证到点准时弹通知(省电也能响)。
 * Android 12+ 精确闹钟需 SCHEDULE_EXACT_ALARM 权限; 无权限时回退普通闹钟并回传提示给前端,
 * 不再静默吞异常 —— 用户能知道闹钟是否真的设上。
 */
public class LedgerBridge {

    private final Context ctx;
    private final WebView web;

    public LedgerBridge(Context c, WebView w) { this.ctx = c.getApplicationContext(); this.web = w; }

    @JavascriptInterface
    public void scheduleAlarm(String key, String title, String text, double whenMs) {
        schedule(key, title, text, (long) whenMs, 0L);
    }

    @JavascriptInterface
    public void scheduleRepeat(String key, String title, String text, double whenMs, double repeatMs) {
        schedule(key, title, text, (long) whenMs, (long) repeatMs);
    }

    @JavascriptInterface
    public void cancel(String key) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null || key == null) return;
            Intent i = new Intent(ctx, LedgerReceiver.class);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(ctx, key.hashCode() & 0x7fffffff, i, flags);
            am.cancel(pi);
        } catch (Exception e) {
            report(false, "取消失败: " + e.getMessage());
        }
    }

    private boolean exactWarnReported = false; // 一次进程内只提示一次缺权限, 避免每次设都弹

    private void schedule(String key, String title, String text, long whenMs, long repeatMs) {
        boolean ok = false;
        String err = "";
        boolean noExact = false; // 是否为"缺精确闹钟权限"导致的非精确回退
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) {
                err = "系统闹钟服务不可用";
            } else {
                Intent i = new Intent(ctx, LedgerReceiver.class);
                i.putExtra("key", key);
                i.putExtra("title", title);
                i.putExtra("text", text);
                int code = (key == null ? 0 : key.hashCode()) & 0x7fffffff;
                int flags = PendingIntent.FLAG_UPDATE_CURRENT;
                if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
                PendingIntent pi = PendingIntent.getBroadcast(ctx, code, i, flags);
                // 已过时: 明确取消(不再静默)
                if (whenMs <= System.currentTimeMillis()) {
                    am.cancel(pi); ok = true;
                } else if (repeatMs > 0) {
                    am.setRepeating(AlarmManager.RTC_WAKEUP, whenMs, repeatMs, pi); ok = true;
                } else if (Build.VERSION.SDK_INT >= 31
                        && ctx.checkSelfPermission(android.Manifest.permission.SCHEDULE_EXACT_ALARM)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    // 无精确闹钟权限: 仍回退普通闹钟(到点照响, 但可能延迟几分钟)。
                    // 缺权限属于可预期状态(非异常), 只在首次回传 err 引导授权, 避免每次重复弹"可能延时"。
                    am.set(AlarmManager.RTC_WAKEUP, whenMs, pi);
                    ok = true;
                    noExact = true;
                    err = "未授予精确闹钟权限, 到点可能延迟. 可到系统设置-闹钟和提醒允许本应用";
                } else if (Build.VERSION.SDK_INT >= 23) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, whenMs, pi); ok = true;
                } else {
                    am.set(AlarmManager.RTC_WAKEUP, whenMs, pi); ok = true;
                }
            }
        } catch (SecurityException se) {
            ok = false; err = "缺少闹钟权限, 请到系统设置开启";
        } catch (Exception e) {
            ok = false; err = "闹钟设置失败: " + (e.getMessage() == null ? e.toString() : e.getMessage());
        }
        // 缺权限但闹钟仍已按普通闹钟设上: 只在首次报告(err 携带具体信息), 之后静默, 避免前端重复弹"可能延时"
        if (noExact && exactWarnReported) { err = ""; ok = true; }
        if (noExact && !err.isEmpty()) exactWarnReported = true;
        report(ok, err);
    }

    /** 前端主动跳转系统「闹钟和提醒」授权页(Android 12+ 才需要; 低版本无此页跳过)。 */
    @JavascriptInterface
    public void requestExactAlarmPermission() {
        if (Build.VERSION.SDK_INT < 31) return;
        try {
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            i.setData(android.net.Uri.parse("package:" + ctx.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
        } catch (Throwable ignore) { /* 该设备/ROM 不支持则忽略 */ }
    }

    // 回传设置结果给前端 window.__alarm(ok, err), 让用户知道闹钟是否真设上
    private void report(final boolean ok, final String err) {
        if (web == null) return;
        final String js = "window.__alarm && window.__alarm(" + ok + "," + quote(err == null ? "" : err) + ")";
        try {
            web.post(() -> { try { web.evaluateJavascript(js, null); } catch (Throwable ignore) {} });
        } catch (Throwable ignore) {}
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default: if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.append("\"").toString();
    }
}
