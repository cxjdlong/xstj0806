package com.homehub.app;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * 备忘闹钟统一调度：MainActivity.setAlarms 与 BootReceiver（重启后恢复）共用。
 * 每次全量重排：先取消上一批 alarm_ids，再一个个排上。
 */
public final class AlarmScheduler {

    public static final String PREFS = "homehub_prefs";
    public static final String KEY_JSON = "alarm_json";
    public static final String KEY_IDS = "alarm_ids";

    private AlarmScheduler() { }

    public static void scheduleAll(Context ctx, String json) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            String src = (json == null) ? "" : json;
            org.json.JSONArray arr = new org.json.JSONArray(src.isEmpty() ? "[]" : src);
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;

            /* 先取消上一批 */
            String prev = sp.getString(KEY_IDS, "");
            if (!prev.isEmpty()) {
                for (String id : prev.split(",")) {
                    if (id.isEmpty()) continue;
                    PendingIntent old = PendingIntent.getBroadcast(ctx, id.hashCode(),
                            new Intent(ctx, AlarmReceiver.class), flags);
                    try { am.cancel(old); } catch (Exception e) { }
                }
            }

            StringBuilder ids = new StringBuilder();
            long now = System.currentTimeMillis();
            long nextAt = Long.MAX_VALUE;
            for (int k = 0; k < arr.length(); k++) {
                org.json.JSONObject o = arr.getJSONObject(k);
                String id = o.optString("id", String.valueOf(k));
                long at = o.optLong("at", 0);
                if (at <= now) continue;
                Intent i = new Intent(ctx, AlarmReceiver.class);
                i.putExtra("title", o.optString("title", "备忘录提醒"));
                i.putExtra("body", o.optString("body", ""));
                i.putExtra("id", id);   /* 传字符串 id：与接收端/AlarmActivity 的通知 id 规则一致 */
                PendingIntent pi = PendingIntent.getBroadcast(ctx, id.hashCode(), i, flags);
                try {
                    /* 记账 App 验证过的做法：setExactAndAllowWhileIdle（省电也准点）+ 无精确权限时退回普通闹钟 */
                    boolean exactOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
                    if (Build.VERSION.SDK_INT >= 23 && exactOk) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                    } else if (Build.VERSION.SDK_INT >= 31) {
                        am.set(AlarmManager.RTC_WAKEUP, at, pi);
                    } else {
                        am.set(AlarmManager.RTC_WAKEUP, at, pi);
                    }
                } catch (Exception e) {
                    try { am.set(AlarmManager.RTC_WAKEUP, at, pi); } catch (Exception e2) { }
                }
                ids.append(id).append(",");
                if (at < nextAt) nextAt = at;
            }

            /* 有待提醒闹钟 → 起「闹钟守护」前台服务让进程常驻（防系统锁屏杀 App 把闹钟清掉）；没有就停掉 */
            if (ids.length() > 0) {
                String txt = "下一个提醒 " + new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                        .format(new java.util.Date(nextAt)) + (arr.length() > 1 ? (" 等 " + arr.length() + " 个") : "");
                GuardService.ensure(ctx, txt);
            } else {
                GuardService.stop(ctx);
            }
            /* 存档：手机重启后 BootReceiver 用 alarm_json 原样恢复（AlarmManager 重启会清空） */
            sp.edit().putString(KEY_IDS, ids.toString()).putString(KEY_JSON, src).apply();
            StringBuilder dg = new StringBuilder();
            dg.append("scheduled=").append(ids.length() > 0 ? ids.toString() : "-")
              .append(" exact=").append(Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
              .append(" notifPerm=").append(Build.VERSION.SDK_INT < 33 || ctx.checkSelfPermission("android.permission.POST_NOTIFICATIONS") == android.content.pm.PackageManager.PERMISSION_GRANTED)
              .append(" in=").append(arr.length());
            Diag.write(ctx, "sched", dg.toString());
        } catch (Exception e) { }
    }
}
