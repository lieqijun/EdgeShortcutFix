package de.robv.android.xposed;

import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模块入口。LSPosed 按 META-INF/xposed/java_init.list 里的类名反射实例化，
 * 再对每个被注入的进程调一次 {@link #handleLoadPackage}。
 *
 * 参数类型是 {@code XC_LoadPackage.LoadPackageParam}，不是本接口里那个同名嵌套类，
 * 别搞混 —— 方法描述符写错的话 LSPosed 会找不到实现，模块表现为「已启用但没反应」。
 */
public interface IXposedHookLoadPackage {

    void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable;
}
