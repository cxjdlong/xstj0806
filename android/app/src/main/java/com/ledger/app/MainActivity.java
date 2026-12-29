package com.ledger.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.webkit.GeolocationPermissions;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.webkit.WebViewAssetLoader;

import java.util.Arrays;

/**
 * 账本 · 安卓离线壳
 * WebViewAssetLoader 内置 assets(真 origin, 断网可用, localStorage 持久)。
 * 定位 → 首页实时天气; 文件选择 → 记账配图/拍照。
 */
public class MainActivity extends Activity {

    private static final String HOST = "appassets.androidplatform.net";
    private static final int FILECHOOSER_RESULTCODE = 1;
    private static final int REQ_LOCATION = 2;

    private WebView web;
    private WebViewAssetLoader assetLoader;
    private ValueCallback<Uri[]> filePathCallback;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 运行时请求定位(实时天气需要)
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
            }, REQ_LOCATION);
        }

        assetLoader = new WebViewAssetLoader.Builder()
                .addPathHandler("/assets/", new WebViewAssetLoader.AssetsPathHandler(this))
                .build();

        web = new WebView(this);
        setContentView(web);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportZoom(false);
        s.setMediaPlaybackRequiresUserGesture(false);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                WebResourceResponse r = assetLoader.shouldInterceptRequest(request.getUrl());
                if (r != null) return r;
                return super.shouldInterceptRequest(view, request);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback callback) {
                callback.invoke(origin, true, false);   // 始终允许本 App 定位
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

        // 闹钟提醒桥(备忘录/保险/年检/限号等到点通知)
        web.addJavascriptInterface(new LedgerBridge(this, web), "LedgerBridge");
        // 导出到系统下载目录桥(前端 window.Android.saveXls)
        web.addJavascriptInterface(new AndroidBridge(this), "Android");
        // 语音识别桥(按住说话)
        web.addJavascriptInterface(new VoiceBridge(this, web), "Voice");
        // Android 13+ 需运行时请求通知权限
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{ android.Manifest.permission.POST_NOTIFICATIONS }, 3);
        }

        web.setBackgroundColor(0xFFF7F1E3);
        web.loadUrl("https://" + HOST + "/assets/index.html");

        // Android 12+ 精确闹钟是特殊权限(无法运行时弹窗), 冷启动时按需引导到系统『闹钟和提醒』页
        maybeGuideExactAlarmPermission();
    }

    /**
     * 精确闹钟权限引导: 仅当未授权 && 本进程/本安装尚未弹过系统授权页才跳转,
     * 避免每次冷启动都打断; 一旦用户已授权则清除标记, 以便日后撤销权限时可再次引导。
     */
    private void maybeGuideExactAlarmPermission() {
        if (Build.VERSION.SDK_INT < 31) return;   // Android 11 及以下无此机制, 直接跳过
        try {
            android.app.AlarmManager am = (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
            if (am == null || am.canScheduleExactAlarms()) {
                // 已授权: 清除"已引导"标记(便于撤销后再次引导), 无需跳转
                getSharedPreferences("ledger_prefs", MODE_PRIVATE)
                        .edit().putBoolean("exactAlarmGuided", false).apply();
                return;
            }
            android.content.SharedPreferences sp = getSharedPreferences("ledger_prefs", MODE_PRIVATE);
            if (sp.getBoolean("exactAlarmGuided", false)) return; // 已引导过, 不再重复打断
            sp.edit().putBoolean("exactAlarmGuided", true).apply();
            Intent i = new Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM);
            i.setData(Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Throwable ignore) { /* 该设备/ROM 不支持则静默跳过 */ }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILECHOOSER_RESULTCODE) {
            if (filePathCallback != null) {
                Uri[] result = null;
                if (resultCode == Activity.RESULT_OK && data != null) {
                    if (data.getData() != null) {
                        result = new Uri[]{data.getData()};
                    } else if (data.getClipData() != null) {
                        int n = data.getClipData().getItemCount();
                        result = new Uri[n];
                        for (int k = 0; k < n; k++) result[k] = data.getClipData().getItemAt(k).getUri();
                    }
                }
                filePathCallback.onReceiveValue(result);
                filePathCallback = null;
            }
        } else {
            super.onActivityResult(requestCode, resultCode, data);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode == 4) {
            VoiceBridge.onPermissionResult(grantResults.length > 0 && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED);
            return;
        }
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        if (web != null) web.onPause();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (web != null) web.onResume();
    }

    @Override
    protected void onDestroy() {
        if (filePathCallback != null) { filePathCallback.onReceiveValue(null); filePathCallback = null; }
        if (web != null) web.destroy();
        super.onDestroy();
    }
}
