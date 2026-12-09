package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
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
 * <p>为什么 root 解决不了：整段判断都在 Edge 自己的进程里，而且在调系统服务
 * <b>之前</b>就短路了（异常在客户端抛）。root 只能改系统服务侧的行为，
 * 拦不住进程内一次普通 Java 方法的返回值，所以只能 hook。
 *
 * <p>hook 点选在 {@code AppOpsManager} 的方法体入口：设了结果就跳过原方法，
 * 那段会抛异常的代码根本不会执行，字符串重载和 int 重载一并覆盖 ——
 * 不管 Edge 走哪条路，拿到的都是「允许」。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "EdgeShortcutFix: ";

    /**
     * true  = 所有 AppOps 检查一律返回 MODE_ALLOWED（默认，按需求「一律放行」）
     * false = 只放行系统不认识的 op（EdgeShortcutPermission 这类厂商私货），
     *         系统真有的 op（相机 / 录音 / 定位…）原样透传
     *
     * <p>全放行的副作用：Edge 会以为自己已经拿到本来被拒的相机、麦克风权限，
     * 于是不再弹系统授权框，等真去调用时在更底层再失败一次 —— 表现为
     * 「点了没反应」而不是「弹框要权限」。觉得别扭就把这里改成 false。
     */
    private static final boolean FORCE_ALL_OPS = true;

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
                        XposedBridge.hookAllMethods(cls, name, ALLOW);
                if (set != null) hooked += set.size();
            } catch (Throwable t) {
                // 某个方法名在当前系统上不存在不算错，继续下一个
                XposedBridge.log(TAG + "hook " + name + " 失败：" + t);
            }
        }
        XposedBridge.log(TAG + "已 hook " + hooked + " 个方法（" + pkg + "）");
    }

    /**
     * 核心回调：在方法体执行前把结果塞进去。
     *
     * <p>返回类型决定塞什么：int 类方法塞 MODE_ALLOWED(0)，
     * void 类方法塞 null（等于让原方法什么都不做，也就不会抛 SecurityException）。
     */
    private static final XC_MethodHook ALLOW = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            if (!(param.method instanceof Method)) return;

            if (!FORCE_ALL_OPS && isKnownOp(param)) {
                // 系统认识的 op 不碰，交给原方法 —— 相机、录音这些照常走系统授权
                return;
            }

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
     * 这个 op 名字在系统里有没有定义。
     *
     * <p>AppOpsManager 把所有 op 名字以 {@code OPSTR_*} 常量公开，比对一遍即可。
     * 查不到就说明是厂商私货（EdgeShortcutPermission 就是），必须放行。
     */
    private static boolean isKnownOp(XC_MethodHook.MethodHookParam param) {
        Object[] args = param.args;
        if (args == null || args.length == 0 || !(args[0] instanceof String)) {
            // 第一个参数是 int 的重载，说明调用方直接传了 op 编号，
            // 那就无从判断是不是私货 —— 交给下面按「不认识」处理
            return false;
        }
        Set<String> known = KNOWN_OPS;
        if (known == null) known = loadKnownOps();
        return known.contains(args[0]);
    }

    private static volatile Set<String> KNOWN_OPS;

    private static synchronized Set<String> loadKnownOps() {
        Set<String> set = KNOWN_OPS;
        if (set != null) return set;
        set = new HashSet<>();
        try {
            for (Field f : AppOpsManager.class.getFields()) {
                if (f.getType() != String.class) continue;
                if (!f.getName().startsWith("OPSTR_")) continue;
                Object v = f.get(null);
                if (v instanceof String) set.add((String) v);
            }
        } catch (Throwable ignored) {
            // 拿不到就当全都不认识，退化成「全部放行」，不影响主功能
        }
        KNOWN_OPS = set;
        return set;
    }
}
