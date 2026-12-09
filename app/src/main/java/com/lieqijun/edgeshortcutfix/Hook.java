package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;
import android.util.Log;

import java.lang.reflect.Executable;
import java.lang.reflect.Method;
import java.util.Locale;

import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import io.github.libxposed.api.XposedModuleInterface;

/**
 * 让 Edge 在非 MIUI 系统上通过 MIUI 专用的「创建快捷方式」检查。
 *
 * <p>背景：Edge 创建桌面快捷方式前会先看 {@code Build.BRAND}，命中
 * {@code xiaomi} / {@code redmi} 就反射调用 MIUI 自己加的 AppOps op
 * （编号 {@link #EDGE_SHORTCUT_OP}）：
 * <pre>AppOpsManager.checkOpNoThrow(10017, uid, packageName)</pre>
 * AOSP / LineageOS 的 AppOpsManager 里没有这个 op，调用会抛
 * IllegalArgumentException，Edge 的 catch 分支把它当成「权限被拒绝」，
 * 于是弹提示并跳到一个包名为空的应用详情页。
 *
 * <p><b>两个容易踩错的点（都是实测踩出来的）：</b>
 * <ol>
 *   <li>走的是 {@code checkOpNoThrow(int, int, String)} 这个 <b>int 重载</b>，
 *       不是 {@code checkOpNoThrow(String, int, String)}。首参是 Integer 而不是
 *       String —— 只判断 String 的拦截器会一次都命中不了。</li>
 *   <li>Edge 拿返回值做的是 {@code switch (String.valueOf(mode))}：
 *       {@code "0"} 走「拒绝」分支，{@code "1"} 才是「放行」。
 *       所以这里要返回 {@link AppOpsManager#MODE_IGNORED}，
 *       返回 MODE_ALLOWED 反而会被判成没权限。</li>
 * </ol>
 *
 * <p>用 libxposed 新 API（102）实现。旧版 {@code de.robv.android.xposed}
 * 在 LSPosed 2.x 上已经不能用：框架注入时会把旧 API 的包名改写成随机串，
 * 而改写后的目标类并不存在，模块会以 ClassNotFoundException 加载失败。
 *
 * <p><b>放行范围只有「创建快捷方式」这一个 op</b>：字符串 op 里带
 * {@link #OP_KEYWORD} 的、或 int op 等于 {@link #EDGE_SHORTCUT_OP} 的才放行，
 * 其余 op（相机、录音、定位…）一律原样交给系统。
 */
public class Hook extends XposedModule {

    private static final String TAG = "EdgeShortcutFix";

    /**
     * MIUI 给「创建快捷方式」分配的 AppOps 编号。Edge 里是硬编码常量
     * {@code const/16 v6, #10017}，和机型、MIUI 版本无关。
     */
    private static final int EDGE_SHORTCUT_OP = 10017;

    /**
     * 名字里带这个子串的 op 才放行，忽略大小写。
     *
     * <p>MIUI 上这个 op 的名字是 {@code EdgeShortcutPermission}（Edge 只把它
     * 当日志标签用，真正的判定走 int 编号）。不用全等比较是因为不同 MIUI 版本
     * 偶尔会换写法（下划线、大小写、OP_ 前缀之类），用关键字能一并覆盖，
     * 同时又不会误伤相机、录音这些真权限。
     */
    private static final String OP_KEYWORD = "shortcut";

    /**
     * 命中目标 op 时返回的值。
     *
     * <p>用 MODE_IGNORED(1) 而不是 MODE_ALLOWED(0)：Edge 把返回值和字符串
     * {@code "0"} / {@code "1"} 做 switch，{@code "0"} 落到拒绝分支。
     * 详见类注释。
     */
    private static final int ALLOW_VALUE = AppOpsManager.MODE_IGNORED;

    /** 只对 Edge 生效。Edge 的各个通道都用 com.microsoft.emmx 前缀 */
    private static final String EDGE_PREFIX = "com.microsoft.emmx";

    /**
     * 要 hook 的方法名。不写死参数表，直接遍历类里所有同名方法 ——
     * checkOpNoThrow 在 API 19 / 30 / 31 各加过一个重载，
     * 写死签名的话换个系统版本就漏。
     */
    private static final String[] METHODS = {
            "checkOpNoThrow",
            "unsafeCheckOpNoThrow",
            "noteOpNoThrow",
            "checkOp",
            "noteOp",
    };

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (pkg == null || !pkg.startsWith(EDGE_PREFIX)) return;

        Class<?> cls;
        try {
            cls = Class.forName("android.app.AppOpsManager", false,
                    param.getDefaultClassLoader());
        } catch (Throwable t) {
            say(Log.ERROR, "找不到 AppOpsManager：" + t);
            return;
        }

        int n = 0;
        for (Method m : cls.getDeclaredMethods()) {
            if (!isWatched(m.getName())) continue;
            try {
                hook(m).intercept(INTERCEPTOR);
                n++;
                say(Log.INFO, "挂上 " + signature(m));
            } catch (Throwable t) {
                say(Log.WARN, "挂 " + signature(m) + " 失败：" + t);
            }
        }
        say(Log.INFO, "已 hook " + n + " 个方法（" + pkg + "）");
    }

    /**
     * 拦截器：只有目标 op 才直接给结果，其余调用一律 proceed 交给原方法。
     *
     * <p>不调 {@code chain.proceed()} 就等于跳过原方法 —— 那段会抛
     * IllegalArgumentException 的代码根本不会执行。
     */
    private final XposedInterface.Hooker INTERCEPTOR = new XposedInterface.Hooker() {
        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object first = firstArg(chain);
            String label;

            if (first instanceof String) {
                String op = (String) first;
                if (!op.toLowerCase(Locale.ROOT).contains(OP_KEYWORD)) {
                    return chain.proceed();   // 不是「创建快捷方式」那个 op
                }
                label = op;
            } else if (first instanceof Number) {
                int op = ((Number) first).intValue();
                if (op != EDGE_SHORTCUT_OP) {
                    return chain.proceed();   // 别的 int op，原样放给系统
                }
                label = "op#" + op;
            } else {
                return chain.proceed();
            }

            Executable ex = chain.getExecutable();
            if (ex instanceof Method) {
                Class<?> rt = ((Method) ex).getReturnType();
                if (rt == int.class) {
                    say(Log.INFO, "放行 " + label + " -> " + ALLOW_VALUE);
                    return ALLOW_VALUE;
                }
                if (rt == void.class) {
                    say(Log.INFO, "放行 " + label + " -> 跳过原方法");
                    return null;
                }
            }
            return chain.proceed();
        }
    };

    private static Object firstArg(XposedInterface.Chain chain) {
        try {
            return chain.getArgs().isEmpty() ? null : chain.getArg(0);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isWatched(String name) {
        for (String m : METHODS) if (m.equals(name)) return true;
        return false;
    }

    private static String signature(Method m) {
        StringBuilder sb = new StringBuilder(m.getName()).append('(');
        Class<?>[] ps = m.getParameterTypes();
        for (int i = 0; i < ps.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(ps[i].getSimpleName());
        }
        return sb.append(") -> ").append(m.getReturnType().getSimpleName()).toString();
    }

    /**
     * 同一份日志写两处：LSPosed 日志（要 root 才看得到）和 logcat（adb 直接能抓）。
     * 排查阶段全靠后者。
     */
    private void say(int priority, String msg) {
        Log.println(priority, TAG, msg);
        try {
            log(priority, TAG, msg);
        } catch (Throwable ignored) {
            // 框架没 attach 时 log 会抛，忽略即可，不影响功能
        }
    }
}
