package com.homehub.app;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.Manifest;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.EditText;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;

/**
 * homeHub · 安卓 WebView 壳
 * 默认加载 http://192.168.10.10:19020 ，服务器地址可在设置里改（首次启动/加载失败/菜单键）。
 */
public class MainActivity extends Activity {

    private static final String PREFS = "homehub_prefs";
    private static final String KEY_SERVER = "server";
    private static final String DEFAULT_SERVER = "https://music.dx66.top:8888";
    private static final int FILECHOOSER_RESULTCODE = 1;
    private static final int REQ_WRITE = 2;
    private static final int REQ_NOTIF = 3;
    private static final int NOTIF_ID = 1001;
    private static final String CH_PLAY = "hh_play";

    private MediaSession mediaSession;
    private NotificationManager notifMgr;
    private boolean playbackServiceStarted = false;
    private AudioManager audioMgr;

    private final BroadcastReceiver mediaBtnReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String a = i == null ? null : i.getAction();
            if ("hh.prev".equals(a)) jsMedia("prev");
            else if ("hh.next".equals(a)) jsMedia("next");
            else jsMedia("toggle");
        }
    };

    private WebView web;
    private ValueCallback<Uri[]> filePathCallback;
    private PowerManager.WakeLock wakeLock;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        handleAlarmIntent(getIntent());

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public void onPageFinished(WebView view, String url) {
                /* 无 NAS 版本（打包参数 -PnoNas=1）：注入标记并刷新一次，首页就隐藏 NAS 设备卡 */
                try {
                    if ("0".equals(getString(R.string.show_nas)) && !nasFlagInjected) {
                        nasFlagInjected = true;
                        view.evaluateJavascript(
                            "(function(){ if(localStorage.getItem('hh-nonas')!=='1'){ localStorage.setItem('hh-nonas','1'); location.reload(); } })()", null);
                    }
                } catch (Exception e) { }
            }

            @Override
            public void onReceivedSslError(WebView view, android.webkit.SslErrorHandler handler, android.net.http.SslError error) {
                try { handler.proceed(); } catch (Exception e) { handler.cancel(); }
            }

            @Override
            public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                Toast.makeText(MainActivity.this, "加载失败：" + description, Toast.LENGTH_SHORT).show();
                showServerDialog();
            }
        });

        try { web.getSettings().setGeolocationEnabled(true); } catch (Exception e) { }
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, android.webkit.GeolocationPermissions.Callback cb) {
                cb.invoke(origin, true, false);
            }

            @Override
            public boolean onShowFileChooser(WebView wv, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                filePathCallback = callback;
                Intent i = params.createIntent();
                try {
                    startActivityForResult(i, FILECHOOSER_RESULTCODE);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });

        web.addJavascriptInterface(new Object() {
            @android.webkit.JavascriptInterface
            public void openSettings() {
                runOnUiThread(new Runnable() { public void run() { showServerDialog(); } });
            }

            /** 保存备份文件到 手机根目录/<folder>/<dateDir>/<fileName>（如 homehub记账/20261229/xxx.json） */
            @android.webkit.JavascriptInterface
            public String saveBackup(String folder, String dateDir, String fileName, String content) {
                try {
                    if (!hasStoragePermission()) {
                        runOnUiThread(new Runnable() { public void run() { requestStoragePermission(); } });
                        return "NEED_PERM";
                    }
                    File dir = new File(Environment.getExternalStorageDirectory(), folder + File.separator + dateDir);
                    if (!dir.exists() && !dir.mkdirs()) return "ERR:无法创建目录 " + dir.getAbsolutePath();
                    File f = new File(dir, fileName);
                    FileOutputStream fos = new FileOutputStream(f);
                    fos.write(content.getBytes("UTF-8"));
                    fos.flush();
                    fos.close();
                    return "OK:" + f.getAbsolutePath();
                } catch (Exception e) {
                    return "ERR:" + e.getMessage();
                }
            }

            /** 播放状态/歌词同步到系统媒体通知（锁屏歌词、控制、进度拖动） */
            @android.webkit.JavascriptInterface
            public void updateMedia(final String json) {
                runOnUiThread(new Runnable() { public void run() {
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(json);
                        String title = o.optString("name", "");
                        String artist = o.optString("singer", "");
                        String lyric = o.optString("lyric", "");
                        boolean playing = o.optBoolean("playing", false);
                        long pos = o.optLong("pos", 0);
                        long dur = o.optLong("dur", 0);
                        if (title.isEmpty()) return;
                        if (mediaSession == null) return;
                        MediaMetadata md = new MediaMetadata.Builder()
                                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                                .putString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE, title)
                                .putString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE, lyric.isEmpty() ? artist : lyric)
                                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur)
                                .build();
                        mediaSession.setMetadata(md);
                        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                                | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                                | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO
                                | PlaybackState.ACTION_STOP;
                        PlaybackState st = new PlaybackState.Builder()
                                .setActions(actions)
                                .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, pos, playing ? 1f : 0f)
                                .build();
                        mediaSession.setPlaybackState(st);
                        showMediaNotification(title, artist, lyric, playing);
                        /* 注意：不要自申请 AudioFocus —— WebView 播放时会自己申请，
                           再申请一次会让 WebView 收到 AUDIOFOCUS_LOSS 把声音停掉（表现为无法播放） */
                    } catch (Exception e) { }
                }});
            }

            /** 同步备忘闹钟：把所有未到期的提醒交给 AlarmManager（到点系统通知，锁屏可见） */
            @android.webkit.JavascriptInterface
            public void setAlarms(final String json) {
                runOnUiThread(new Runnable() { public void run() {
                    try {
                        /* 权限先点头：Android 13+ 通知权限没给的话，到点通知会被系统丢掉（=不响） */
                        if (Build.VERSION.SDK_INT >= 33
                                && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                            try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF); } catch (Exception e) { }
                        }
                        AlarmScheduler.scheduleAll(MainActivity.this, json);
                        /* Android 12+ 精确闹钟权限没给时，引导一次到系统页面开启（Android 13+ 有 USE_EXACT_ALARM 应已直接允许） */
                        AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
                        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                        if (Build.VERSION.SDK_INT >= 31 && am != null && !am.canScheduleExactAlarms()
                                && sp.getString("exactAsked", null) == null) {
                            sp.edit().putString("exactAsked", "1").apply();
                            try {
                                startActivity(new Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.parse("package:" + getPackageName())));
                            } catch (Exception e) { }
                        }
                    } catch (Exception e) { }
                }});
            }

            /** 一键申请「忽略电池优化」（系统弹窗点"允许"即免冻结） */
            @android.webkit.JavascriptInterface
            public void requestBatteryOpt() {
                runOnUiThread(new Runnable() { public void run() {
                    boolean opened = false;
                    String[] actions = new String[]{
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                    };
                    for (String act : actions) {
                        try {
                            Intent i = new Intent(act);
                            if (Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS.equals(act)
                                    || Settings.ACTION_APPLICATION_DETAILS_SETTINGS.equals(act)) {
                                i.setData(Uri.parse("package:" + getPackageName()));
                            }
                            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(i);
                            opened = true;
                            Diag.write(MainActivity.this, "ui", "batteryOpt page=" + act);
                            break;
                        } catch (Exception e) {
                            Diag.write(MainActivity.this, "ui", "batteryOpt fail " + act + " " + e.getClass().getSimpleName());
                        }
                    }
                    try {
                        Toast.makeText(MainActivity.this, opened ? "请在系统页面里允许本应用后台/不优化"
                                : "该机型无此入口：请到 设置→电池→耗电管理 手动给本应用放行", Toast.LENGTH_LONG).show();
                    } catch (Exception e) { }
                }});
            }

            /** 是否已在电池优化白名单 */
            @android.webkit.JavascriptInterface
            public boolean isIgnoringBatteryOpt() {
                try {
                    android.os.PowerManager pm = (android.os.PowerManager) getSystemService(POWER_SERVICE);
                    return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
                } catch (Exception e) { return false; }
            }

            /** 打开本 App 的系统设置页（开通知/后台/自启动/电池优化用） */
            @android.webkit.JavascriptInterface
            public void openAppSettings() {
                runOnUiThread(new Runnable() { public void run() {
                    try {
                        startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) { }
                }});
            }

            /** 诊断：把原生闹钟侧状态（排程/广播/响铃/音量/权限）回传给页面上报 */
            @android.webkit.JavascriptInterface
            public String alarmDiag() {
                try {
                    SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
                    AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("ver", getPackageManager().getPackageInfo(getPackageName(), 0).versionName);
                    o.put("exact", Build.VERSION.SDK_INT < 31 || (am != null && am.canScheduleExactAlarms()));
                    o.put("notif", Build.VERSION.SDK_INT < 33 || checkSelfPermission("android.permission.POST_NOTIFICATIONS") == PackageManager.PERMISSION_GRANTED);
                    o.put("ids", sp.getString("alarm_ids", ""));
                    o.put("json", sp.getString("alarm_json", ""));
                    o.put("diag", sp.getString("alarm_diag", ""));
                    return o.toString();
                } catch (Exception e) {
                    return "{}";
                }
            }

            /** 试响：立刻按闹钟方式响一次（验证后台/锁屏响铃） */
            @android.webkit.JavascriptInterface
            public void ringTest() {
                runOnUiThread(new Runnable() { public void run() {
                    try {
                        Intent si = new Intent(MainActivity.this, AlarmReceiver.class);
                        si.putExtra("title", "闹钟试响");
                        si.putExtra("body", "能听到铃声/震动就说明响铃正常");
                        si.putExtra("id", "test");
                        sendBroadcast(si);
                    } catch (Exception e) { }
                }});
            }

            @android.webkit.JavascriptInterface
            public void clearMedia() {
                runOnUiThread(new Runnable() { public void run() {
                    try {
                        if (notifMgr != null) notifMgr.cancel(NOTIF_ID);
                        stopPlaybackService();
                        if (mediaSession != null) {
                            mediaSession.setPlaybackState(new PlaybackState.Builder()
                                    .setState(PlaybackState.STATE_STOPPED, 0, 0).build());
                        }
                    } catch (Exception e) { }
                }});
            }
        }, "HomeHubNative");

        initMedia();

        web.setBackgroundColor(0xFFF6F9FF);

        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        String saved = sp.getString(KEY_SERVER, null);
        if (saved == null) saved = DEFAULT_SERVER;
        web.loadUrl(saved);

        // 首次启动提示授予「所有文件访问」：用于记账备份保存到手机根目录 homehub记账/
        if (saved != null && !hasStoragePermission() && sp.getString("askedStorage", null) == null) {
            sp.edit().putString("askedStorage", "1").apply();
            web.postDelayed(new Runnable() { public void run() { showStorageDialog(); } }, 1200);
        }
    }

    private void showStorageDialog() {
        new AlertDialog.Builder(this)
                .setTitle("开启文件权限")
                .setMessage("用于把记账备份保存到手机根目录的「homehub记账/日期/」文件夹。\n下一步请在系统页面打开「允许访问所有文件」。")
                .setPositiveButton("去开启", (d, w) -> requestStoragePermission())
                .setNegativeButton("以后再说", null)
                .show();
    }

    /** 播放时启动前台服务（mediaPlayback），后台/锁屏不被冻结 */
    private void ensurePlaybackService() {
        if (playbackServiceStarted) return;
        try {
            Intent si = new Intent(this, PlaybackService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(si); else startService(si);
            playbackServiceStarted = true;
        } catch (Exception e) { }
    }

    private void stopPlaybackService() {
        try { stopService(new Intent(this, PlaybackService.class)); } catch (Exception e) { }
        playbackServiceStarted = false;
    }

    private void initMedia() {
        audioMgr = (AudioManager) getSystemService(AUDIO_SERVICE);
        mediaSession = new MediaSession(this, "homehub_playback");
        mediaSession.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS | MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        mediaSession.setCallback(new MediaSession.Callback() {
            /** 蓝牙耳机/车载方向盘等媒体按键（上一首/下一首/播放暂停） */
            @Override public boolean onMediaButtonEvent(Intent i) {
                try {
                    android.view.KeyEvent ke = (i != null && i.getExtras() != null)
                            ? (android.view.KeyEvent) i.getExtras().get(Intent.EXTRA_KEY_EVENT) : null;
                    if (ke != null && ke.getAction() == android.view.KeyEvent.ACTION_DOWN) {
                        switch (ke.getKeyCode()) {
                            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY: jsMedia("play"); return true;
                            case android.view.KeyEvent.KEYCODE_MEDIA_PAUSE: jsMedia("pause"); return true;
                            case android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE: jsMedia("toggle"); return true;
                            case android.view.KeyEvent.KEYCODE_HEADSETHOOK: jsMedia("toggle"); return true;
                            case android.view.KeyEvent.KEYCODE_MEDIA_NEXT: jsMedia("next"); return true;
                            case android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS: jsMedia("prev"); return true;
                            case android.view.KeyEvent.KEYCODE_MEDIA_STOP: jsMedia("pause"); return true;
                        }
                    }
                } catch (Exception e) { }
                return super.onMediaButtonEvent(i);
            }
            @Override public void onPlay() { jsMedia("play"); }
            @Override public void onPause() { jsMedia("pause"); }
            @Override public void onStop() { jsMedia("pause"); }
            @Override public void onSkipToNext() { jsMedia("next"); }
            @Override public void onSkipToPrevious() { jsMedia("prev"); }
            @Override public void onSeekTo(long pos) { jsMedia("seek:" + pos); }
        });
        mediaSession.setActive(true);
        notifMgr = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel ch = new NotificationChannel(CH_PLAY, "播放控制", NotificationManager.IMPORTANCE_LOW);
            ch.setLockscreenVisibility(Notification.VISIBILITY_PUBLIC);
            ch.setShowBadge(false);
            notifMgr.createNotificationChannel(ch);
        }
        IntentFilter f = new IntentFilter();
        f.addAction("hh.prev"); f.addAction("hh.next"); f.addAction("hh.toggle");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(mediaBtnReceiver, f, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(mediaBtnReceiver, f);
        // 定位权限（天气用）
        try {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
                    && checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, 9007);
            }
        } catch (Exception e) { }
        // 通知权限（Android 13+）
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) {
                try { requestPermissions(new String[]{"android.permission.POST_NOTIFICATIONS"}, REQ_NOTIF); } catch (Exception e) { }
            }
        }
    }

    private void jsMedia(final String cmd) {
        runOnUiThread(new Runnable() { public void run() {
            try {
                if (web != null) web.evaluateJavascript("window.__hhMedia&&window.__hhMedia('" + cmd + "')", null);
            } catch (Exception e) { }
        }});
    }

    private PendingIntent mediaBtnPi(String action, int req) {
        Intent i = new Intent(action);
        i.setPackage(getPackageName());
        int fl = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) fl |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(this, req, i, fl);
    }

    private void showMediaNotification(String title, String artist, String lyric, boolean playing) {
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            int fl = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= 23) fl |= PendingIntent.FLAG_IMMUTABLE;
            PendingIntent piOpen = PendingIntent.getActivity(this, 0, open, fl);

            Notification.Builder b = (Build.VERSION.SDK_INT >= 26) ? new Notification.Builder(this, CH_PLAY) : new Notification.Builder(this);
            b.setSmallIcon(R.mipmap.ic_launcher);
            b.setLargeIcon(BitmapFactory.decodeResource(getResources(), R.mipmap.ic_launcher));
            b.setContentTitle(title);
            b.setContentText(lyric.isEmpty() ? artist : lyric);
            b.setContentIntent(piOpen);
            b.setVisibility(Notification.VISIBILITY_PUBLIC);
            b.setOngoing(playing);
            b.setOnlyAlertOnce(true);
            b.setShowWhen(false);
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_previous, "上一首", mediaBtnPi("hh.prev", 1)).build());
            if (playing) b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_pause, "暂停", mediaBtnPi("hh.toggle", 2)).build());
            else b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_play, "播放", mediaBtnPi("hh.toggle", 2)).build());
            b.addAction(new Notification.Action.Builder(android.R.drawable.ic_media_next, "下一首", mediaBtnPi("hh.next", 3)).build());
            b.setStyle(new Notification.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken())
                    .setShowActionsInCompactView(0, 1, 2));
            Notification n = b.build();
            notifMgr.notify(NOTIF_ID, n);
            PlaybackService.sNotif = n;
            if (playing) ensurePlaybackService();
        } catch (Exception e) { }
    }

    private boolean hasStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        return checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED;
    }

    /** 申请「所有文件访问」(Android 11+) 或写外存权限(旧版) */
    private void requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Intent i = new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                startActivity(i);
            } catch (Exception e) {
                try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)); } catch (Exception e2) { }
            }
        } else {
            requestPermissions(new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE}, REQ_WRITE);
        }
    }

    private void loadServer(String url) {
        if (url == null) return;
        url = url.trim();
        if (url.isEmpty()) return;
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "http://" + url;
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_SERVER, url).apply();
        web.loadUrl(url);
    }

    private void showServerDialog() {
        SharedPreferences sp = getSharedPreferences(PREFS, MODE_PRIVATE);
        final EditText et = new EditText(this);
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        et.setText(sp.getString(KEY_SERVER, DEFAULT_SERVER));
        et.setSelection(et.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("homeHub 服务器地址")
                .setView(et)
                .setPositiveButton("连接", (d, w) -> loadServer(et.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(0, 1, 0, "设置服务器地址");
        menu.add(0, 2, 1, "刷新");
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(MenuItem item) {
        if (item.getItemId() == 1) { showServerDialog(); return true; }
        if (item.getItemId() == 2) { web.reload(); return true; }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) { showServerDialog(); return true; }
        return super.onKeyDown(keyCode, event);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILECHOOSER_RESULTCODE) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == Activity.RESULT_OK && data != null && data.getData() != null) {
                    result = new Uri[]{data.getData()};
                }
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    private long lastBackTs = 0;
    private boolean nasFlagInjected = false;

    @Override
    public void onBackPressed() {
        if (web == null) { super.onBackPressed(); return; }
        /* 侧滑/返回键：只在当前板块内部返回（交给页面 pageSwipeBack），不跨板块回首页；
           在首页根目录时：2 秒内再按一次退出 App */
        web.evaluateJavascript(
                "(function(){var p=(location.pathname.split('/').pop()||'index.html');" +
                "if(p!=='index.html'){ try{ if(typeof pageSwipeBack==='function') pageSwipeBack(120); }catch(e){} return 'stay'; }" +
                "return 'root';})()",
                new android.webkit.ValueCallback<String>() {
                    @Override
                    public void onReceiveValue(String v) {
                        String s = v == null ? "" : v.replace("\"", "");
                        if ("stay".equals(s)) return;
                        long now = System.currentTimeMillis();
                        if (now - lastBackTs < 2000) {
                            finish();
                        } else {
                            lastBackTs = now;
                            Toast.makeText(MainActivity.this, "再按一次返回键退出", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleAlarmIntent(intent);
    }

    /** 点闹钟通知进来：停止响铃 + 亮屏/锁屏上直接显示 */
    private void handleAlarmIntent(Intent intent) {
        try {
            if (intent == null || !intent.getBooleanExtra("alarm", false)) return;
            try { stopService(new Intent(this, AlarmService.class)); } catch (Exception e) { }
            try {
                getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                if (Build.VERSION.SDK_INT >= 27) {
                    setShowWhenLocked(true);
                    setTurnScreenOn(true);
                }
            } catch (Exception e) { }
        } catch (Exception e) { }
    }

    @Override
    protected void onPause() {
        // 不调用 web.onPause()：让 WebView 里的音乐在后台/锁屏时继续播放
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
                if (pm != null) {
                    wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "homehub:playback");
                    wakeLock.setReferenceCounted(false);
                }
            }
            if (wakeLock != null && !wakeLock.isHeld()) wakeLock.acquire(6 * 60 * 60 * 1000L);
        } catch (Exception e) { }
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception e) { }
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(mediaBtnReceiver); } catch (Exception e) { }
        try { if (mediaSession != null) { mediaSession.setActive(false); mediaSession.release(); } } catch (Exception e) { }
        try { if (notifMgr != null) notifMgr.cancel(NOTIF_ID); } catch (Exception e) { }
        stopPlaybackService();
        try { if (wakeLock != null && wakeLock.isHeld()) wakeLock.release(); } catch (Exception e) { }
        if (filePathCallback != null) { filePathCallback.onReceiveValue(null); filePathCallback = null; }
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
