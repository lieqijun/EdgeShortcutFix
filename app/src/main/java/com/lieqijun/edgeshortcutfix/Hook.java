package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;

import java.lang.reflect.Method;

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
 * AOSP / LineageOS 的 AppOpsManager 里没有这个 op，返回的不是 0，
 * Edge 就判定「没有创建快捷方式权限」，弹提示并跳到一个包名为空的应用详情页。
 *
 * <p><b>只 hook 这一个方法</b>：{@code checkOpNoThrow(int, int, String)}。
 * Edge 的调用点写死了这个签名，别的重载（{@code unsafeCheckOpNoThrow}、
 * {@code noteOp}、{@code checkOp}、以及 op 传字符串的变体）它根本不会调，
 * 挂上去只是白增加改动面，所以一律不碰。
 *
 * <p><b>最容易踩错的点：</b>走的是 <b>int 重载</b>，不是
 * {@code checkOpNoThrow(String, int, String)}。首参是 Integer 而不是 String ——
 * 只判断 String 的拦截器一次都命中不了，表现为「模块已启用但毫无反应」。
 *
 * <p>Edge 拿到 mode 后做的是 {@code switch (String.valueOf(mode))}：
 * 只有 {@code "0"}（MODE_ALLOWED）会落到「继续创建」分支；{@code "1"} 走拒绝，
 * 其它值（LineageOS 上未知 op 通常给 2 / 3）直接落到默认分支，一样是拒绝。
 * 所以放行值必须是 {@link AppOpsManager#MODE_ALLOWED}。
 *
 * <p>用 libxposed 新 API（102）实现。旧版 {@code de.robv.android.xposed}
 * 在 LSPosed 2.x 上已经不能用：框架注入时会把旧 API 的包名改写成随机串，
 * 而改写后的目标类并不存在，模块会以 ClassNotFoundException 加载失败。
 *
 * <p>模块刻意不写任何日志，也没有界面 —— 启用即生效，不需要打开任何东西。
 */
public class Hook extends XposedModule {

    /**
     * MIUI 给「创建快捷方式」分配的 AppOps 编号。Edge 里是硬编码常量
     * {@code const/16 v6, #10017}，和机型、MIUI 版本无关。
     */
    private static final int EDGE_SHORTCUT_OP = 10017;

    /**
     * 命中目标 op 时返回的值。
     *
     * <p>MODE_ALLOWED(0) 才是 Edge 认的「有权限」。它把 mode 转成字符串做 switch，
     * 只有 "0" 会继续往下创建快捷方式，其余值（含未知 op 在 LineageOS 上返回的
     * 2 / 3）都落到拒绝分支。
     */
    private static final int ALLOW_VALUE = AppOpsManager.MODE_ALLOWED;

    /** 只对 Edge 生效。Edge 的各个通道都用 com.microsoft.emmx 前缀 */
    private static final String EDGE_PREFIX = "com.microsoft.emmx";

    /** Edge 实际调用的就是这一个签名 */
    private static final String TARGET_METHOD = "checkOpNoThrow";
    private static final Class<?>[] TARGET_PARAMS = { int.class, int.class, String.class };

    @Override
    public void onPackageLoaded(XposedModuleInterface.PackageLoadedParam param) {
        String pkg = param.getPackageName();
        if (pkg == null || !pkg.startsWith(EDGE_PREFIX)) return;

        try {
            Class<?> cls = Class.forName("android.app.AppOpsManager", false,
                    param.getDefaultClassLoader());
            Method m = cls.getDeclaredMethod(TARGET_METHOD, TARGET_PARAMS);
            hook(m).intercept(INTERCEPTOR);
        } catch (Throwable ignored) {
            // 系统上没有这个重载就什么都不做，不影响 Edge 其它功能
        }
    }

    /**
     * 拦截器：op 不是 10017 就原样 proceed，是才直接给 MODE_ALLOWED。
     *
     * <p>不调 {@code chain.proceed()} 就等于跳过原方法，那段会出错的系统代码
     * 根本不会执行。
     */
    private final XposedInterface.Hooker INTERCEPTOR = new XposedInterface.Hooker() {
        @Override
        public Object intercept(XposedInterface.Chain chain) throws Throwable {
            Object first;
            try {
                first = chain.getArg(0);
            } catch (Throwable t) {
                return chain.proceed();
            }
            if (first instanceof Number && ((Number) first).intValue() == EDGE_SHORTCUT_OP) {
                return ALLOW_VALUE;
            }
            return chain.proceed();   // 别的 op，原样交给系统
        }
    };
}
