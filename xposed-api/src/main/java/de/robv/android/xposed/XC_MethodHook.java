package de.robv.android.xposed;

import java.lang.reflect.Member;

/**
 * 方法 hook 回调。
 *
 * before 里调 {@code param.setResult(x)} 会直接跳过原方法并把 x 当返回值 ——
 * 这正是我们要的：不去执行 AppOpsManager 里那段会抛异常的代码。
 */
public abstract class XC_MethodHook {

    protected void beforeHookedMethod(MethodHookParam param) throws Throwable {
    }

    protected void afterHookedMethod(MethodHookParam param) throws Throwable {
    }

    public static class MethodHookParam {
        /** 被 hook 的方法本身，可用来读参数类型、返回类型 */
        public Member method;
        public Object thisObject;
        public Object[] args;

        private Object result;
        private Throwable throwable;

        public Object getResult() {
            return result;
        }

        public void setResult(Object result) {
            this.result = result;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public void setThrowable(Throwable throwable) {
            this.throwable = throwable;
        }

        public boolean hasThrowable() {
            return throwable != null;
        }

        public Object getResultOrThrowable() throws Throwable {
            if (throwable != null) throw throwable;
            return result;
        }
    }

    /** hookAllMethods 返回的句柄，调 unhook() 可撤销。我们用不到，但类型要对得上。 */
    public static class Unhook {
        public void unhook() {
        }
    }
}
