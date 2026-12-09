package de.robv.android.xposed.callbacks;

/**
 * 进程加载回调的参数容器。
 *
 * 真实实现里它还继承了 XCallback.Param，但我们只读那四个 public 字段，
 * 父类是谁不影响字节码（JVM 方法描述符只关心本类的二进制名），
 * 所以桩里省掉父类，少一个类少一份出错可能。
 */
public abstract class XC_LoadPackage {

    public static class LoadPackageParam {
        /** 当前进程所属的包名 */
        public String packageName;
        /** 进程名，主进程与包名相同，子进程形如 pkg:sandboxed_process0 */
        public String processName;
        /** 该应用的 ClassLoader，用来加载应用自己的类 */
        public ClassLoader classLoader;
        /** 是不是该应用的第一个进程（Application 只在这个进程里创建） */
        public boolean isFirstApplication;
    }
}
