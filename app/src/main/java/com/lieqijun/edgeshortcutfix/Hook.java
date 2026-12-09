package com.lieqijun.edgeshortcutfix;

import android.app.AppOpsManager;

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
 * 的才放行，其余 op（相机、录音、定位…）一律原样透传，不碰系统原有的授权判断。
 */
public class Hook implements IXposedHookLoadPackage {

    private static final String TAG = "EdgeShortcutFix: ";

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
     *
     * <p>五个都挂上：不确定 Edge 具体调的是哪一个（带 NoThrow 的和不带的、
     * int 返回的和 void 返回的），全挂上才不会漏。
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
        // 这行是排查的起点：没有它说明模块根本没被注入（作用域没勾 / 没强停 Edge）
        XposedBridge.log(TAG + "已 hook " + hooked + " 个方法（" + pkg + "）");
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

            String op = firstArgAsString(param);
            if (op == null) {
                // 第一个参数是 int 的重载，传的是 op 编号不是名字，判断不出是哪个 op。
                // 这种一律不动，宁可漏也不误伤；日志里记一次方便排查。
                if (!loggedIntOp) {
                    loggedIntOp = true;
                    Object first = (param.args != null && param.args.length > 0)
                            ? param.args[0] : "?";
                    XposedBridge.log(TAG + "遇到按编号调用的重载（op=" + first
                            + "），无法判断是不是目标 op，已原样透传");
                }
                return;
            }

            // 诊断用：把系统里没有的 op 名记下来。Edge 真正查的那个一定会出现在这里，
            // 万一它不叫 EdgeShortcutPermission，看日志就知道该匹配什么。
            if (!isSystemOp(op) && seenUnknown.add(op)) {
                XposedBridge.log(TAG + "Edge 查询了非系统 op：" + op);
            }

            if (!op.toLowerCase(Locale.ROOT).contains(OP_KEYWORD)) {
                return;   // 不是「创建快捷方式」那个 op，原样交给系统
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

    private static String firstArgAsString(XC_MethodHook.MethodHookParam param) {
        Object[] args = param.args;
        if (args == null || args.length == 0) return null;
        Object first = args[0];
        return (first instanceof String) ? (String) first : null;
    }

    /** 已经记过的未知 op，避免同一个名字刷屏 */
    private static final Set<String> seenUnknown = ConcurrentHashMap.newKeySet();

    /** 只记一次 */
    private static volatile boolean loggedIntOp;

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
