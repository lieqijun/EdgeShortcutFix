# Edge 快捷方式修复

LSPosed 模块。让 Edge 在 LineageOS / 类原生系统上不再卡在「创建快捷方式权限被拒绝」。

## 问题

Edge 在装 PWA、创建桌面快捷方式之前会先判断系统厂商。`Build.BRAND`
转小写后含 `xiaomi` / `redmi` 时，它会去查 MIUI 自己加的那条 AppOp：

```java
// 反射调用，op 是硬编码的 int 编号 10017
Method m = AppOpsManager.class.getDeclaredMethod(
        "checkOpNoThrow", int.class, int.class, String.class);
int mode = (int) m.invoke(appOps, 10017, uid, packageName);
```

`EdgeShortcutPermission` 只是它打日志用的标签，不是 op 名 —— 真正的判定
走的是 int 编号 `10017`。

这条 op 是 MIUI 私有的，AOSP / LineageOS 的 `AppOpsManager` 里没有。
系统对未知编号不会返回 `MODE_ALLOWED(0)`，Edge 拿到非 0 的结果就判定
「没有创建快捷方式权限」，于是弹提示，并跳到一个**包名为空**的应用详情页。

## 做法

在 Edge 进程里**只 hook 一个方法**：`AppOpsManager.checkOpNoThrow(int, int, String)`。
op 不是 `10017` 就原样 `proceed`，是才直接返回 `MODE_ALLOWED`。

Edge 的调用点写死了这个签名，`unsafeCheckOpNoThrow` / `noteOp` / `checkOp` /
op 传字符串的那些变体它根本不会调，所以一个都不挂 —— 改动面越小越好。

两个实测踩出来的坑，改代码前先看一眼：

1. **首参是 `Integer` 不是 `String`。** Edge 走的是 int 重载，拦截器开头如果写
   `if (!(first instanceof String)) return chain.proceed();`，就一次都命中不了。
2. **放行值必须是 `MODE_ALLOWED(0)`。** Edge 把 mode 转成字符串做 switch，
   只有 `"0"` 会继续往下创建快捷方式。

因为是在方法体入口就把结果塞进去，那段会出错的系统代码根本不会执行。

## 用法

1. 装上 APK
2. LSPosed 里启用模块，作用域勾选 **Edge**（`com.microsoft.emmx`）
3. 重新打开 Edge

没有图标、没有界面、不写日志 —— 装完启用就生效，不需要打开任何东西。
应用列表里找不到它是正常的，图标只出现在 LSPosed 的模块列表里。

作用域里预置了 `com.microsoft.emmx`。`scope.list` 只是「建议作用域」，LSPosed 只在
首次注册模块时读一次 —— 如果之前装过旧版本、作用域存成了空，它不会再覆盖，
需要手动勾选。

Edge 已经在运行时改了作用域或重新启用模块，要把 Edge 停掉再开 —— hook 是在
进程启动时挂上去的，不重启不生效。

## 放行范围

只放行 op 编号 `10017` 这一个，其余全部原样透传 —— 相机、录音、定位这些
照常走系统授权，不受影响。Edge 的其它 AppOps 调用也一个都不碰。

要改，动 `Hook.java` 里的 `EDGE_SHORTCUT_OP`。

## 已知取舍

只挂了一个签名，代价是 Edge 哪天换了调用方式（改用 `unsafeCheckOpNoThrow`，
或者 op 传字符串而不是编号），模块会**静默失效** —— 没有日志，看不出是没注入
还是没命中。真遇到了就按当时的实际调用点改 `TARGET_METHOD` / `TARGET_PARAMS`。

## 构建

CI 在 GitHub Actions 上跑，`ubuntu-latest` + JDK 17 + Gradle 9.6.0 + AGP 9.5.0，
`compileSdk 37`（Android 17）。签名用私有仓库 `lieqijun/keystore` 里的 `app.p12`。

用的是 **libxposed 新 API 102**（`io.github.libxposed:api:102.0.0`，Maven Central），
`compileOnly` 引入、不打进 APK —— 运行时这些类由 LSPosed 提供。

不用旧的 `de.robv.android.xposed`：LSPosed 2.x 注入时会把旧 API 的包名改写成随机串，
而改写后的目标类并不存在，旧模块会以 `ClassNotFoundException` 直接加载失败。

```
./gradlew :app:assembleRelease
```
