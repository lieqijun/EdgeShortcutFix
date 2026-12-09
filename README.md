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

在 Edge 进程里 hook `AppOpsManager` 上这几个方法的**全部重载**，只对目标 op
生效（字符串 op 含 `shortcut`，或 int op 等于 `10017`），别的 op 一律原样交给系统：

| 方法 | 原行为 | 遇到目标 op 时 |
| --- | --- | --- |
| `checkOpNoThrow` | 返回 int，未知 op 结果非 0 | 返回 `MODE_ALLOWED` |
| `unsafeCheckOpNoThrow` | 同上，跳过权限校验的变体 | 返回 `MODE_ALLOWED` |
| `noteOpNoThrow` | 记账，返回 int | 返回 `MODE_ALLOWED` |
| `checkOp` | 失败抛 `SecurityException` | 直接跳过，不抛 |
| `noteOp` | 同上 | 直接跳过，不抛 |

两个实测踩出来的坑，改代码前先看一眼：

1. **首参是 `Integer` 不是 `String`。** Edge 走的是 int 重载，拦截器开头如果写
   `if (!(first instanceof String)) return chain.proceed();`，就一次都命中不了 ——
   日志里只有「已 hook N 个方法」，没有任何一条拦截记录。
2. **放行值必须是 `MODE_ALLOWED(0)`。** Edge 把 mode 转成字符串做 switch，
   只有 `"0"` 会继续往下创建快捷方式。

按方法名 hook 全部重载，不写死参数表 —— `checkOpNoThrow` 在 API 19 / 30 / 31
各加过一个重载，写死签名换个系统版本就漏。

因为是在方法体入口就把结果塞进去，那段会出错的代码根本不会执行。

## 用法

1. 装上 APK
2. LSPosed 里启用模块，作用域勾选 **Edge**（`com.microsoft.emmx`）
3. 强行停止 Edge，再重新打开
4. LSPosed 日志里应该出现：

   ```
   EdgeShortcutFix: 已 hook 5 个方法（com.microsoft.emmx）
   ```

   数字可能不是 5，取决于系统版本上有几个重载。

作用域里预置了 `com.microsoft.emmx`。`scope.list` 只是「建议作用域」，LSPosed 只在
首次注册模块时读一次 —— 如果之前装过旧版本、作用域存成了空，它不会再覆盖，
需要手动勾选。

## 放行范围

只放行两类：

- 字符串 op 里带 `shortcut` 的（MIUI 上就是 `EdgeShortcutPermission` 这一个）
- int op 等于 `10017` 的（Edge 实际走的这条路）

其余全部原样透传 —— 相机、录音、定位这些照常走系统授权，不受影响。

用关键字而不是全等，是因为不同 MIUI 版本偶尔会换写法（下划线、大小写、`OP_` 前缀），
关键字能一并覆盖。要改，动 `Hook.java` 里的 `OP_KEYWORD` / `EDGE_SHORTCUT_OP`。

## 排查

装好后 LSPosed 日志（或 `adb logcat -s EdgeShortcutFix`）里应该先出现：

```
EdgeShortcutFix: 已 hook 20 个方法（com.microsoft.emmx）
```

没有这行 → 模块没被注入：作用域没勾 Edge，或者勾完没强行停止 Edge。

有这行但点「添加到主屏幕」时没有新的 `放行 op#10017 -> 0`，说明 Edge 换了调用路径 ——
那就得重新定位 hook 点，不是改个常量能解决的。

正常命中时每次点添加都会看到：

```
EdgeShortcutFix: 放行 op#10017 -> 0
```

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
