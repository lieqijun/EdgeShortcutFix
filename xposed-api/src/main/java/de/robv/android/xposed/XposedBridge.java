package de.robv.android.xposed;

import java.lang.reflect.Member;
import java.util.Set;

/**
 * 框架入口。桩里全是空实现 —— 这些方法体永远不会被真的执行，
 * 编译期只为拿到签名，运行期由 LSPosed 提供的真实类顶替。
 */
public final class XposedBridge {

    private XposedBridge() {
    }

    /** 往 LSPosed 日志里写一行 */
    public static void log(String text) {
    }

    public static void log(Throwable t) {
    }

    public static XC_MethodHook.Unhook hookMethod(Member hookMethod, XC_MethodHook callback) {
        return null;
    }

    /**
     * 按方法名 hook 全部重载，不看参数表 —— 正好用来对付
     * checkOpNoThrow 这种有 3~5 个重载、还随 API 级别增加的方法。
     */
    public static Set<XC_MethodHook.Unhook> hookAllMethods(
            Class<?> hookClass, String methodName, XC_MethodHook callback) {
        return null;
    }

    /** 框架的 Xposed API 版本号 */
    public static int getXposedVersion() {
        return 0;
    }
}
