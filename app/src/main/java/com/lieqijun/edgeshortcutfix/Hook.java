package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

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
 * <p><b>放行范围只有「创建快捷方式」这一个 op</b>：名字里带 {@link #OP_KEYWORD}
 * 的才放行，其余 op（相机、录音、定位…）一律原样透传。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "EdgeShortcutFix";

    /** 同一份日志同时写 LSPosed 和 logcat：没有 root 时靠 logcat 才能抓到 */
    private static void log(String msg) {
        XposedBridge.log(TAG + ": " + msg);
        Log.i(TAG, msg);
    }

    /**
     * 名字里带这个子串的 op 才放行，忽略大小写。
     *
     * <p>MIUI 上这个 op 叫 {@code EdgeShortcutPermission}。不用全等比较是因为
     * 不同 MIUI 版本 / 机型偶尔会换写法（下划线、大小写、OP_ 前缀之类），
     * 用关键字能一并覆盖，同时又不会误伤相机、录音这些真权限。
     */
    private static final String OP_KEYWORD = "shortcut";

    /**
     * 要 hook 的方法名。按名字 hook 全部重载，不写死参数表 ——
     * checkOpNoThrow 在 API 19 / 30 / 31 各加过一个重载，
     * 写死签名的话换个系统版本就漏。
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

        log("进程启动：" + pkg + " / " + lpparam.processName);

        Class<?> cls;
        try {
            cls = Class.forName("android.app.AppOpsManager", false, lpparam.classLoader);
        } catch (Throwable t) {
            log("找不到 AppOpsManager：" + t);
            return;
        }

        int hooked = 0;
        for (String name : METHODS) {
            try {
                Set<XC_MethodHook.Unhook> set =
                        XposedBridge.hookAllMethods(cls, name, ONLY_TARGET_OP);
                if (set != null) hooked += set.size();
            } catch (Throwable t) {
                log("hook " + name + " 失败：" + t);
            }
        }
        log("已 hook " + hooked + " 个方法（" + pkg + "）");

        // 把系统上实际存在的这几个方法签名列出来，方便确认重载覆盖全了
        try {
            for (Method m : cls.getDeclaredMethods()) {
                if (!isWatched(m.getName())) continue;
                StringBuilder sb = new StringBuilder("  重载 ").append(m.getName()).append('(');
                Class<?>[] ps = m.getParameterTypes();
                for (int i = 0; i < ps.length; i++) {
                    if (i > 0) sb.append(", ");
                    sb.append(ps[i].getSimpleName());
                }
                sb.append(") -> ").append(m.getReturnType().getSimpleName());
                log(sb.toString());
            }
        } catch (Throwable t) {
            log("列重载失败：" + t);
        }
    }

    private static boolean isWatched(String name) {
        for (String m : METHODS) if (m.equals(name)) return true;
        return false;
    }

    /**
     * 核心回调：只有目标 op 才在方法体执行前塞结果。
     *
     * <p>返回类型决定塞什么：int 类方法塞 MODE_ALLOWED(0)，
     * void 类方法塞 null（等于让原方法什么都不做，也就不会抛 SecurityException）。
     */
    private static final XC_MethodHook ONLY_TARGET_OP = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!(param.method instanceof Method)) return;

            Method m = (Method) param.method;
            Object[] args = param.args;
            Object first = (args != null && args.length > 0) ? args[0] : null;

            // 每个不同的 (方法, 首参) 组合只记一次，够看清 Edge 查了什么，又不刷屏
            String key = m.getName() + "#" + first;
            if (seenCalls.size() < 60 && seenCalls.add(key)) {
                String mark = (first instanceof String && !isSystemOp((String) first))
                        ? "  ← 非系统 op" : "";
                log("调用 " + m.getName() + " 首参=" + first
                        + " 参数=" + (args == null ? 0 : args.length) + mark);
            }

            if (!(first instanceof String)) {
                // 第一个参数是 int 的重载，传的是 op 编号不是名字，判断不出是哪个 op
                return;
            }

            String op = (String) first;
            if (!op.toLowerCase(Locale.ROOT).contains(OP_KEYWORD)) {
                return;   // 不是「创建快捷方式」那个 op，原样交给系统
            }

            Class<?> rt = m.getReturnType();
            if (rt == int.class) {
                param.setResult(AppOpsManager.MODE_ALLOWED);
                log("放行 " + op + " -> MODE_ALLOWED");
            } else if (rt == void.class) {
                param.setResult(null);
                log("放行 " + op + " -> 跳过原方法");
            }
        }
    };

    /** 已经记过的调用组合，避免刷屏 */
    private static final Set<String> seenCalls = ConcurrentHashMap.newKeySet();

    /** 系统自带的 op 名单，懒加载一次 */
    private static volatile Set<String> SYSTEM_OPS;

    /**
     * 这个 op 名在系统里有没有定义。
     *
     * <p>AppOpsManager 把所有 op 名字以 {@code OPSTR_*} 常量公开，比对一遍即可。
     * 查不到就说明是厂商私货（EdgeShortcutPermission 就是）。
     */
    private static boolean isSystemOp(String op) {
        Set<String> set = SYSTEM_OPS;
        if (set == null) {
            Set<String> tmp = new HashSet<>();
            try {
                for (Field f : AppOpsManager.class.getFields()) {
                    if (f.getType() != String.class) continue;
                    if (!f.getName().startsWith("OPSTR_")) continue;
                    Object v = f.get(null);
                    if (v instanceof String) tmp.add((String) v);
                }
            } catch (Throwable ignored) {
                // 拿不到就当全都不认识，只会让日志多一点，不影响功能
            }
            SYSTEM_OPS = set = tmp;
        }
        return set.contains(op);
    }
}
