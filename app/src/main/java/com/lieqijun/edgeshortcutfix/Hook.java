package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;

import java.lang.reflect.Method;
import java.util.Set;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 让 Edge 在非 MIUI 系统上通过 MIUI 专用的「创建快捷方式」检查。
 *
 * <p>背景：Edge 安装 PWA / 创建桌面快捷方式前会先看厂商，命中 xiaomi / redmi
 * 时反射调用
 * <pre>AppOpsManager.checkOpNoThrow("EdgeShortcutPermission", uid, pkg)</pre>
 * 只有返回 {@code MODE_ALLOWED} 才继续。这个 op 是 MIUI 自己加的，
 * AOSP / LineageOS 的 AppOpsManager 里没有 —— 客户端 {@code strOpToOp()}
 * 找不到映射会抛 IllegalArgumentException，Edge 当成「权限被拒绝」，
 * 于是弹提示并跳到一个包名为空的应用详情页。
 *
 * <p>hook 点选在 {@code AppOpsManager} 的方法体入口：设了结果就跳过原方法，
 * 那段会抛异常的代码根本不会执行。
 *
 * <p><b>放行范围只有一个 op</b>：{@link #TARGET_OP}。别的 op（相机、录音、定位…）
 * 一律原样透传，不碰系统原有的授权判断。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "EdgeShortcutFix: ";

    /**
     * 只放行这一个 AppOp，别的一概不碰。
     *
     * <p>比较用 {@link String#equalsIgnoreCase}：MIUI 上这个 op 的写法是
     * {@code EdgeShortcutPermission}，但不同版本 / 机型偶有大小写差异，
     * 忽略大小写更稳。
     */
    private static final String TARGET_OP = "EdgeShortcutPermission";

    /**
     * 要 hook 的方法名。按名字 hook 全部重载，不写死参数表 ——
     * checkOpNoThrow 在 API 19 / 30 / 31 各加过一个重载，
     * 写死签名的话换个系统版本就漏。
     *
     * <p>五个都挂上：不确定 Edge 具体调的是哪一个（带 NoThrow 的和不带的、
     * int 返回的和 void 返回的），全挂上才不会漏。过滤在回调里做，
     * 只对 {@link #TARGET_OP} 生效。
     */
    private static final String[] METHODS = {
            "checkOpNoThrow",        // int 返回，不抛异常，最常用
            "unsafeCheckOpNoThrow",  // 同上，跳过权限校验的变体
            "noteOpNoThrow",         // 记账用，同样返回 int
            "checkOp",               // void，失败抛 SecurityException
            "noteOp",                // void，同上
    };

    /** 只对 Edge 生效。Edge 的各个通道都用 com.microsoft.emmx 前缀 */
    private static final String EDGE_PREFIX = "com.microsoft.emmx";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        String pkg = lpparam.packageName;
        if (pkg == null || !pkg.startsWith(EDGE_PREFIX)) return;

        Class<?> cls;
        try {
            cls = Class.forName("android.app.AppOpsManager", false, lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + "找不到 AppOpsManager：" + t);
            return;
        }

        int hooked = 0;
        for (String name : METHODS) {
            try {
                Set<XC_MethodHook.Unhook> set =
                        XposedBridge.hookAllMethods(cls, name, ONLY_TARGET_OP);
                if (set != null) hooked += set.size();
            } catch (Throwable t) {
                // 某个方法名在当前系统上不存在不算错，继续下一个
                XposedBridge.log(TAG + "hook " + name + " 失败：" + t);
            }
        }
        XposedBridge.log(TAG + "已 hook " + hooked + " 个方法（" + pkg + "）");
    }

    /**
     * 核心回调：只有 op 是 {@link #TARGET_OP} 时才在方法体执行前塞结果。
     *
     * <p>返回类型决定塞什么：int 类方法塞 MODE_ALLOWED(0)，
     * void 类方法塞 null（等于让原方法什么都不做，也就不会抛 SecurityException）。
     */
    private static final XC_MethodHook ONLY_TARGET_OP = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!(param.method instanceof Method)) return;
            if (!isTargetOp(param)) return;   // 不是这个 op，原样交给系统

            Class<?> rt = ((Method) param.method).getReturnType();
            if (rt == int.class) {
                param.setResult(AppOpsManager.MODE_ALLOWED);
            } else if (rt == void.class) {
                param.setResult(null);
            }
            // 其余返回类型（目前不存在）不动，避免塞错类型把进程搞崩
        }
    };

    /**
     * 这次调用的第一个参数是不是 {@link #TARGET_OP}。
     *
     * <p>第一个参数是 int 的重载，传的是 op 编号而不是名字，没法判断是哪个 op ——
     * 这种一律不动，宁可漏也不误伤。真遇到了会打一条日志，方便回头排查。
     */
    private static boolean isTargetOp(XC_MethodHook.MethodHookParam param) {
        Object[] args = param.args;
        if (args == null || args.length == 0) return false;

        Object first = args[0];
        if (first instanceof String) {
            return TARGET_OP.equalsIgnoreCase((String) first);
        }

        if (!loggedIntOp) {
            loggedIntOp = true;
            XposedBridge.log(TAG + "遇到按编号调用的重载（op=" + first
                    + "），无法判断是不是目标 op，已原样透传");
        }
        return false;
    }

    /** 只记一次，避免刷屏 */
    private static volatile boolean loggedIntOp;
}
