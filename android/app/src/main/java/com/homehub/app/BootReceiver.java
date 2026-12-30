package com.homehub.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

/** 手机重启/改时间后 AlarmManager 里的闹钟会被系统清空 → 按存档重新排一遍 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(AlarmScheduler.PREFS, Context.MODE_PRIVATE);
            String json = sp.getString(AlarmScheduler.KEY_JSON, "");
            if (json != null && !json.isEmpty()) AlarmScheduler.scheduleAll(ctx, json);
        } catch (Exception e) { }
    }
}
