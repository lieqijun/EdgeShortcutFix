package com.lieqijun.edgeshortcutfix;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/**
 * 模块自带的说明页。
 *
 * <p>LSPosed 对「没有任何 Activity 的模块」会提示异常，所以留一个页面；
 * 顺便做个自检，告诉用户模块到底有没有被注入。
 */
public class MainActivity extends Activity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        TextView tv = findViewById(R.id.tvBody);
        tv.setText(buildText());
    }

    private String buildText() {
        StringBuilder sb = new StringBuilder();

        sb.append("作用\n")
                .append("Edge 装 PWA / 创建桌面快捷方式前，会判断系统是不是 MIUI。")
                .append("命中 xiaomi / redmi 时它去查一个 MIUI 自己加的 AppOps：\n")
                .append("    EdgeShortcutPermission\n\n")
                .append("LineageOS 的框架里没有这个 op，查询直接抛异常，")
                .append("Edge 当成「创建快捷方式权限被拒绝」，弹提示并跳到一个包名为空的应用详情页。\n\n")
                .append("本模块在 Edge 进程内 hook AppOpsManager 的 checkOpNoThrow 全系列方法，")
                .append("只对这个 op 返回 MODE_ALLOWED，那段会抛异常的代码根本不会执行。")
                .append("其余 op（相机、录音、定位…）原样交给系统，不受影响。\n\n");

        sb.append("用法\n")
                .append("1. LSPosed 里启用本模块\n")
                .append("2. 作用域勾选「Edge」（包名 com.microsoft.emmx）\n")
                .append("3. 强行停止 Edge，再重新打开\n")
                .append("4. LSPosed 日志里应能看到 EdgeShortcutFix: 已 hook N 个方法\n\n");

        sb.append("自检\n").append(check());

        return sb.toString();
    }

    /**
     * 反射查一下 XposedBridge 在不在。
     *
     * <p>注意：模块自己的进程通常不在作用域里，查不到是正常的，
     * 不代表模块没生效 —— 真正要确认的是 LSPosed 日志里有没有 EdgeShortcutFix 那一行。
     */
    private String check() {
        try {
            Class<?> c = Class.forName("de.robv.android.xposed.XposedBridge");
            Object v = c.getMethod("getXposedVersion").invoke(null);
            return "XposedBridge 可见，API 版本 " + v + "（本进程已被注入）";
        } catch (Throwable t) {
            return "本进程未被注入（正常：作用域只勾 Edge 即可）。\n"
                    + "请到 LSPosed 日志里确认有 “EdgeShortcutFix: 已 hook N 个方法”。";
        }
    }
}
