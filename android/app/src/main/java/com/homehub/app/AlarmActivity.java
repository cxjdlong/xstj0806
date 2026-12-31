package com.homehub.app;

import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 全屏闹钟(锁屏/息屏也能弹出显示) —— 复用记账 App 已验证的方案。
 * 展示 当前时间 + 提醒标题 + 内容; 「知道了」关闭(停铃停震+取消通知)。
 */
public class AlarmActivity extends Activity {

    private TextView clock;
    private TextView date;
    private final Handler h = new Handler(Looper.getMainLooper());
    private String key;

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateClock();
            h.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);

        // 锁屏/息屏也亮屏显示(Android 9+ 用官方 API; 低版本用窗口 flag)
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true);
            setTurnScreenOn(true);
        }
        Window win = getWindow();
        win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (Build.VERSION.SDK_INT < 27) {
            win.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                    | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                    | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD);
        }
        win.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0xFFF7F1E3));

        Intent it = getIntent();
        key = it.getStringExtra("key");
        String title = it.getStringExtra("title");
        String text = it.getStringExtra("text");
        if (title == null || title.isEmpty()) title = "备忘录提醒";
        if (text == null) text = "";

        setContentView(buildUi(title, text));
        updateClock();
    }

    @Override
    protected void onResume() {
        super.onResume();
        h.postDelayed(ticker, 1000L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        h.removeCallbacks(ticker);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null) key = intent.getStringExtra("key");
    }

    private void updateClock() {
        Date now = new Date();
        if (clock != null)
            clock.setText(new SimpleDateFormat("HH:mm", Locale.CHINA).format(now));
        if (date != null)
            date.setText(new SimpleDateFormat("yyyy年M月d日 EEEE", Locale.CHINA).format(now));
    }

    private View buildUi(String title, String text) {
        // 根: 深色满屏, 纵向
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF1E1713);
        root.setPadding(dp(20), dp(56), dp(20), dp(24));
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        // 大时钟
        clock = new TextView(this);
        clock.setText("--:--");
        clock.setTextColor(0xFFFFFFFF);
        clock.setTextSize(76);
        clock.setTypeface(Typeface.create("sans-serif-thin", Typeface.BOLD));
        clock.setGravity(Gravity.CENTER);
        root.addView(clock, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 日期
        date = new TextView(this);
        date.setTextColor(0xFFD8CBB8);
        date.setTextSize(16);
        date.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.setMargins(0, dp(6), 0, dp(22));
        root.addView(date, dlp);

        // 分隔
        View line = new View(this);
        line.setBackgroundColor(0x33FFFFFF);
        root.addView(line, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(1)));

        // 可滚动内容区(标题+备忘文字), 内容多可滚动
        ScrollView sv = new ScrollView(this);
        sv.setFillViewport(true);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(4), dp(22), dp(4), dp(4));
        inner.setGravity(Gravity.CENTER_HORIZONTAL);

        TextView tv = new TextView(this);
        tv.setText("🔔 " + title);
        tv.setTextColor(0xFFF0C9A0);
        tv.setTextSize(20);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        inner.addView(tv, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView content = new TextView(this);
        content.setText(text.isEmpty() ? "该提醒到点了" : text);
        content.setTextColor(0xFFFFFFFF);
        content.setTextSize(30);
        content.setGravity(Gravity.CENTER);
        content.setTypeface(null, Typeface.BOLD);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, dp(26), 0, dp(10));
        inner.addView(content, clp);

        sv.addView(inner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams svlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(sv, svlp);

        // 底部关闭按钮
        Button done = new Button(this);
        done.setText("知道了");
        done.setTextColor(0xFFFFFFFF);
        done.setTextSize(18);
        done.setAllCaps(false);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(30));
        bg.setColor(0xFFC26B4A);
        done.setBackground(bg);
        done.setOnClickListener(v -> dismiss());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                dp(240), dp(58));
        blp.topMargin = dp(14);
        blp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(done, blp);

        return root;
    }

    private void dismiss() {
        try { stopService(new android.content.Intent(this, AlarmService.class)); } catch (Throwable ignore) {}
        try {
            android.content.Intent st = new android.content.Intent(this, AlarmReceiver.class).setAction(AlarmService.ACTION_STOP);
            android.content.Intent it0 = getIntent();
            if (it0 != null) {
                st.putExtra("id", it0.getStringExtra("key"));
                st.putExtra("kind", it0.getStringExtra("kind"));
                st.putExtra("tag", it0.getStringExtra("tag"));
            }
            sendBroadcast(st);
        } catch (Throwable ignore) {}
        // 取消同一条通知(与 receiver 相同的 id 规则)
        if (key != null) {
            try {
                NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nm != null) nm.cancel(key.hashCode() & 0x7fffffff);
            } catch (Throwable ignore) {}
        }
        finish();
    }

    private int dp(float v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
