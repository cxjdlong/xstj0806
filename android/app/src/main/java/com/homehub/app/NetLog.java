package com.homehub.app;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.cert.X509Certificate;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSession;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** 原生侧日志上报：把排程/收到广播/响铃结果直接 POST 到自己的服务器（自签证书也放行） */
public final class NetLog {

    private NetLog() { }

    private static void trustAll() {
        try {
            TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
                public void checkClientTrusted(X509Certificate[] c, String a) { }
                public void checkServerTrusted(X509Certificate[] c, String a) { }
                public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
            }};
            SSLContext sc = SSLContext.getInstance("TLS");
            sc.init(null, tm, new java.security.SecureRandom());
            HttpsURLConnection.setDefaultSSLSocketFactory(sc.getSocketFactory());
            HttpsURLConnection.setDefaultHostnameVerifier(new HostnameVerifier() {
                public boolean verify(String h, SSLSession s) { return true; }
            });
        } catch (Exception e) { }
    }

    public static void post(Context ctx, String ev, String msg) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("homehub_prefs", Context.MODE_PRIVATE);
            String base = sp.getString("server", "https://music.dx66.top:8888");
            if (base == null || base.isEmpty()) base = "https://music.dx66.top:8888";
            if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
            if (base.startsWith("https")) trustAll();
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("ev", ev);
            o.put("native", true);
            o.put("msg", msg == null ? "" : msg);
            o.put("t", System.currentTimeMillis());
            URL u = new URL(base + "/api/hh/alarm-log");
            HttpURLConnection c = (HttpURLConnection) u.openConnection();
            c.setRequestMethod("POST");
            c.setConnectTimeout(4000);
            c.setReadTimeout(4000);
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json");
            byte[] b = o.toString().getBytes("UTF-8");
            c.getOutputStream().write(b);
            c.getOutputStream().flush();
            c.getOutputStream().close();
            c.getResponseCode();
            c.disconnect();
        } catch (Exception e) { }
    }
}
