# Edge 快捷方式修复

LSPosed 模块。让 Edge 在 LineageOS / 类原生系统上不再卡在「创建快捷方式权限被拒绝」。

## 问题

Edge 在装 PWA、创建桌面快捷方式之前会先判断系统厂商。检测到
`Build.MANUFACTURER` / `Build.BRAND` 里有 `xiaomi` / `redmi` 时，它反射调用

```java
AppOpsManager.checkOpNoThrow("EdgeShortcutPermission", uid, packageName)
```

只有返回 `MODE_ALLOWED` 才继续往下走。

`EdgeShortcutPermission` 是 MIUI 自己加的 AppOp，AOSP / LineageOS 的
`AppOpsManager` 里没有这条映射。客户端 `strOpToOp()` 查表查不到，直接抛
`IllegalArgumentException`，Edge 把它当成「权限被拒绝」，于是弹提示，
并跳到一个**包名为空**的应用详情页 —— 因为那个 op 对应的权限本来就不存在。

## 做法

在 Edge 进程里 hook `AppOpsManager` 上这几个方法的**全部重载**，但只对
`EdgeShortcutPermission` 这一个 op 生效，别的 op 一律原样交给系统：

| 方法 | 原行为 | 遇到目标 op 时 |
| --- | --- | --- |
| `checkOpNoThrow` | 返回 int，未知 op 抛 `IllegalArgumentException` | 返回 `MODE_ALLOWED` |
| `unsafeCheckOpNoThrow` | 同上，跳过权限校验的变体 | 返回 `MODE_ALLOWED` |
| `noteOpNoThrow` | 记账，返回 int | 返回 `MODE_ALLOWED` |
| `checkOp` | 失败抛 `SecurityException` | 直接跳过，不抛 |
| `noteOp` | 同上 | 直接跳过，不抛 |

按方法名 hook 全部重载，不写死参数表 —— `checkOpNoThrow` 在 API 19 / 30 / 31
各加过一个重载，写死签名换个系统版本就漏。

因为是在方法体入口就把结果塞进去，那段会抛异常的代码根本不会执行。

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

只放行名字里带 `shortcut` 的 op（MIUI 上就是 `EdgeShortcutPermission` 这一个），
其余全部原样透传 —— 相机、录音、定位这些照常走系统授权，不受影响。

用关键字而不是全等，是因为不同 MIUI 版本偶尔会换写法（下划线、大小写、`OP_` 前缀），
关键字能一并覆盖。要改，动 `Hook.java` 里的 `OP_KEYWORD`。

如果 Edge 改成按 op 编号调用（第一个参数是 int 的重载），判断不出是哪个 op，
会原样透传 —— 日志里会留一行提示。

## 排查

装好后 LSPosed 日志里应该先出现：

```
EdgeShortcutFix: 已 hook 5 个方法（com.microsoft.emmx）
```

没有这行 → 模块没被注入：作用域没勾 Edge，或者勾完没强行停止 Edge。

有这行但还是被拒绝 → 看有没有下面这类：

```
EdgeShortcutFix: Edge 查询了非系统 op：xxxx
```

这行会把 Edge 真正查的 op 名打出来。如果它不是 `EdgeShortcutPermission`
（比如带了下划线），按它的实际名字调 `OP_KEYWORD` 就行。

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
