package com.ledger.app;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import java.util.ArrayList;

/**
 * 按住说话的语音桥：Voice.begin() 开始并持续听（说话停顿也续听，绝不提前结束），
 * 直到 Voice.stop()（用户松手）才把最终识别结果回调 JS window.__voice(text)。
 * 按住期间的中间结果作实时回填(仍可再改)。
 */
public class VoiceBridge {

    public static VoiceBridge instance;
    private final Activity act;
    private final WebView web;
    private SpeechRecognizer sr;
    private boolean pendingPerm;
    private volatile boolean active;   // 是否仍在“按住”状态
    private int restarts;

    public VoiceBridge(Activity a, WebView w) { this.act = a; this.web = w; instance = this; }

    @JavascriptInterface
    public void begin() {
        if (act == null) return;
        if (act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingPerm = true;
            act.requestPermissions(new String[]{ Manifest.permission.RECORD_AUDIO }, 4);
            return;
        }
        startHolding();
    }

    public static void onPermissionResult(boolean granted) {
        VoiceBridge b = instance;
        if (b != null && b.pendingPerm) {
            b.pendingPerm = false;
            if (granted) b.startHolding();
            else b.callJs(null);
        }
    }

    private void startHolding() {
        active = true; restarts = 0;
        doStart();
    }

    @JavascriptInterface
    public void stop() {
        active = false;
        try { if (sr != null) sr.stopListening(); } catch (Exception ignore) {}
    }

    @JavascriptInterface
    public void cancel() {
        active = false;
        try { if (sr != null) sr.cancel(); } catch (Exception ignore) {}
    }

    private void doStart() {
        try {
            if (sr != null) { sr.destroy(); sr = null; }
            sr = SpeechRecognizer.createSpeechRecognizer(act);
            sr.setRecognitionListener(listener);
            Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
            i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "zh-CN");
            i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
            // 加长静音容忍，避免按住中间因短暂停顿被系统提前结束
            try {
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 120000L);
                i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 60000L);
            } catch (Throwable ignore) {}
            sr.startListening(i);
        } catch (Exception e) { callJs(null); }
    }

    private final RecognitionListener listener = new RecognitionListener() {
        @Override public void onReadyForSpeech(Bundle p) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float v) {}
        @Override public void onBufferReceived(byte[] b) {}
        @Override public void onEndOfSpeech() { keepIfHolding(); }
        @Override public void onError(int err) { if (!active) callJs(null); else keepIfHolding(); }
        @Override public void onEvent(int eventType, Bundle params) {}
        @Override public void onResults(Bundle r) {
            String t = pick(r);
            if (active) { callJs(t); keepIfHolding(); }   // 中间态实时回填 + 续听
            else callJs(t);                                // 松手后的最终结果
        }
        @Override public void onPartialResults(Bundle r) {
            String t = pick(r);
            if (active && t != null) callJs(t);            // 按住期间实时文字
        }
    };

    // 仍在按住但系统自动结束 → 自动续听，直到用户真正松手(此时 active=false)
    private void keepIfHolding() {
        if (!active) return;
        if (restarts < 6) { restarts++; doStart(); }
    }

    private String pick(Bundle r) {
        if (r == null) return null;
        ArrayList<String> m = r.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        return (m != null && !m.isEmpty()) ? m.get(0) : null;
    }

    private void callJs(String text) {
        try {
            final String js = (text == null) ? "window.__voice && window.__voice(null)"
                    : "window.__voice && window.__voice(" + JSON.quote(text) + ")";
            act.runOnUiThread(() -> { try { web.evaluateJavascript(js, null); } catch (Throwable ignore) {} });
        } catch (Throwable ignore) {}
    }

    private static class JSON {
        static String quote(String s) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : s.toCharArray()) {
                switch (c) {
                    case '"': sb.append("\\\""); break;
                    case '\\': sb.append("\\\\"); break;
                    case '\n': sb.append("\\n"); break;
                    case '\r': sb.append("\\r"); break;
                    case '\t': sb.append("\\t"); break;
                    default: if (c < 0x20) sb.append(String.format("\\u%04x", (int) c)); else sb.append(c);
                }
            }
            return sb.append("\"").toString();
        }
    }
}
