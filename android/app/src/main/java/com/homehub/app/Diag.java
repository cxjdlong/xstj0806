package com.homehub.app;

import android.content.Context;
import android.content.SharedPreferences;

/** 原生侧诊断日志：写 prefs（页面可读）+ 直接上报服务器 */
public final class Diag {
    private Diag() { }

    public static void write(Context ctx, String tag, String msg) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("homehub_prefs", Context.MODE_PRIVATE);
            String prev = sp.getString("alarm_diag", "");
            String rec = "[" + new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA).format(new java.util.Date())
                    + "] " + tag + ": " + msg;
            String all = prev.isEmpty() ? rec : (rec + "\n" + prev);
            if (all.length() > 3000) all = all.substring(0, 3000);
            sp.edit().putString("alarm_diag", all).apply();
        } catch (Exception e) { }
        try {
            final Context c = ctx.getApplicationContext();
            final String ev = tag, ms = msg;
            new Thread(new Runnable() { public void run() { NetLog.post(c, "native:" + ev, ms); } }).start();
        } catch (Exception e) { }
    }
}
