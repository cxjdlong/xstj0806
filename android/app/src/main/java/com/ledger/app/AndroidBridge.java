package com.ledger.app;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.webkit.JavascriptInterface;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

/**
 * window.Android 桥: 把导出内容(xls/html)写到系统公共下载目录「Download/账本导出」,
 * 用户用文件管理器即可看到。Android 10+ 走 MediaStore(RELATIVE_PATH), 低版本直接写公共目录文件。
 * 前端 window.Android.saveXls(name, html) 同步返回 boolean。
 */
public class AndroidBridge {

    private static final String EXPORT_DIR = "账本导出";
    private final Context ctx;

    public AndroidBridge(Context c) { this.ctx = c.getApplicationContext(); }

    @JavascriptInterface
    public boolean saveXls(String name, String html) {
        try {
            String fname = sanitize(name);
            byte[] data = (html == null ? "" : html).getBytes("UTF-8");
            if (Build.VERSION.SDK_INT >= 29) {
                // 用 MediaStore 写入公共下载目录(作用域存储下唯一可靠写公共下载的办法)
                ContentResolver cr = ctx.getContentResolver();
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fname);
                cv.put(MediaStore.Downloads.MIME_TYPE, "application/vnd.ms-excel");
                cv.put(MediaStore.Downloads.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + File.separator + EXPORT_DIR);
                Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) return false;
                OutputStream os = cr.openOutputStream(uri);
                if (os == null) return false;
                os.write(data);
                os.flush();
                os.close();
                return true;
            } else {
                // Android 9 及以下: 直接写公共下载目录(需 WRITE_EXTERNAL_STORAGE)
                File dir = new File(
                        Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        EXPORT_DIR);
                if (!dir.exists() && !dir.mkdirs()) return false;
                File f = new File(dir, fname);
                FileOutputStream fos = new FileOutputStream(f);
                fos.write(data);
                fos.flush();
                fos.close();
                return true;
            }
        } catch (Exception e) {
            return false;
        }
    }

    // 文件名清洗: 只取文件名去掉路径分隔符, 防注入到目录; 保留中文与扩展名
    private static String sanitize(String name) {
        if (name == null || name.trim().isEmpty()) name = "账本账单_导出.xls";
        name = name.trim();
        name = name.replaceAll("[/\\\\:*?\"<>|]", "_");
        if (!name.toLowerCase().endsWith(".xls")) name += ".xls";
        if (name.length() > 80) name = name.substring(name.length() - 80);
        return name;
    }
}
