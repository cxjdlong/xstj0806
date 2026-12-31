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

    /** 改某条闹钟的时间（贪睡）+1 小时/自定义分钟；返回是否找到 */
    public static boolean snooze(Context ctx, String id, int minutes) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString(KEY_JSON, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(json == null || json.isEmpty() ? "[]" : json);
            boolean hit = false;
            for (int k = 0; k < arr.length(); k++) {
                org.json.JSONObject o = arr.getJSONObject(k);
                if (id != null && id.equals(o.optString("id"))) {
                    o.put("at", System.currentTimeMillis() + minutes * 60000L);
                    hit = true;
                }
            }
            if (hit) scheduleAll(ctx, arr.toString());
            return hit;
        } catch (Exception e) { return false; }
    }

    /** 从待响列表里删掉一条（用户点关闭） */
    public static void removeOne(Context ctx, String id) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString(KEY_JSON, "[]");
            org.json.JSONArray arr = new org.json.JSONArray(json == null || json.isEmpty() ? "[]" : json);
            org.json.JSONArray out = new org.json.JSONArray();
            for (int k = 0; k < arr.length(); k++) {
                org.json.JSONObject o = arr.getJSONObject(k);
                if (id != null && id.equals(o.optString("id"))) continue;
                out.put(o);
            }
            scheduleAll(ctx, out.toString());
        } catch (Exception e) { }
    }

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
                    for (int rc : new int[]{id.hashCode(), id.hashCode() + 13}) {
                        PendingIntent old = PendingIntent.getBroadcast(ctx, rc,
                                new Intent(ctx, AlarmReceiver.class), flags);
                        try { am.cancel(old); } catch (Exception e) { }
                    }
                }
            }

            StringBuilder ids = new StringBuilder();
            long now = System.currentTimeMillis();
            for (int k = 0; k < arr.length(); k++) {
                org.json.JSONObject o = arr.getJSONObject(k);
                String id = o.optString("id", String.valueOf(k));
                long at = o.optLong("at", 0);
                if (at <= now) continue;
                Intent i = new Intent(ctx, AlarmReceiver.class);
                i.putExtra("title", o.optString("title", "备忘录提醒"));
                i.putExtra("body", o.optString("body", ""));
                i.putExtra("id", id);   /* 传字符串 id：与接收端/AlarmActivity 的通知 id 规则一致 */
                i.putExtra("kind", o.optString("kind", ""));
                i.putExtra("tag", o.optString("tag", ""));
                PendingIntent pi = PendingIntent.getBroadcast(ctx, id.hashCode(), i, flags);
                boolean exactOk = Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms();
                /* 双排：① 系统闹钟级 setAlarmClock（系统当用户闹钟处理，Doze/省电都放行，还会显示临近闹钟图标）
                       ② 精确闹钟 setExactAndAllowWhileIdle（记账 App 验证那档）
                   两个不同 requestCode 各自独立，谁先到点谁触发，接收端 4 秒去重防双响 */
                try {
                    PendingIntent show = PendingIntent.getActivity(ctx, id.hashCode() + 7,
                            new Intent(ctx, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                                    .putExtra("alarm", true), flags);
                    am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, show), pi);
                } catch (Exception e) {
                    Diag.write(ctx, "sched", "setAlarmClock ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
                }
                try {
                    Intent i2 = new Intent(ctx, AlarmReceiver.class);
                    i2.putExtra("title", o.optString("title", "备忘录提醒"));
                    i2.putExtra("body", o.optString("body", ""));
                    i2.putExtra("id", id);
                    i2.putExtra("kind", o.optString("kind", ""));
                    i2.putExtra("tag", o.optString("tag", ""));
                    PendingIntent pi2 = PendingIntent.getBroadcast(ctx, id.hashCode() + 13, i2, flags);
                    if (Build.VERSION.SDK_INT >= 23 && exactOk) {
                        am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi2);
                    } else {
                        am.set(AlarmManager.RTC_WAKEUP, at, pi2);
                    }
                } catch (Exception e) {
                    Diag.write(ctx, "sched", "setExact ERR " + e.getClass().getSimpleName() + ":" + e.getMessage());
                }
                ids.append(id).append(",");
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
