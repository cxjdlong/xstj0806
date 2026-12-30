package com.homehub.app;

import android.content.Context;

/** 调试日志占位（排查期用来上报排程/广播/响铃状态，现已停用；保留空实现以免改动其它类） */
public final class Diag {
    private Diag() { }
    public static void write(Context ctx, String tag, String msg) { /* 已停用 */ }
}
