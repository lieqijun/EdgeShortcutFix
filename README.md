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

## 为什么 root 解决不了

整段判断都在 Edge 自己的进程里完成，而且**在调用系统服务之前就短路了**：
异常是在客户端抛的，请求根本没到 `AppOpsService`。

所以这些办法都没用：

- `cmd appops set <pkg> EdgeShortcutPermission allow` —— 系统不认识这个 op 名，命令直接报错
- 手改 `/data/system/appops.xml` —— 加进去了也没人读，客户端先抛异常
- 给 Edge 补一条权限记录 —— 这个 op 压根不是权限，没有可授权的实体

root 只能改系统服务侧的行为，改不了进程内一次普通 Java 方法的返回值。
只有进程内 hook 能解决。

## 做法

在 Edge 进程里 hook `AppOpsManager` 上这几个方法的**全部重载**：

| 方法 | 原行为 | hook 后 |
| --- | --- | --- |
| `checkOpNoThrow` | 返回 int，未知 op 抛 `IllegalArgumentException` | 返回 `MODE_ALLOWED` |
| `unsafeCheckOpNoThrow` | 同上，跳过权限校验的变体 | 返回 `MODE_ALLOWED` |
| `noteOpNoThrow` | 记账，返回 int | 返回 `MODE_ALLOWED` |
| `checkOp` | 失败抛 `SecurityException` | 直接跳过，不抛 |
| `noteOp` | 同上 | 直接跳过，不抛 |

按方法名 hook 全部重载，不写死参数表 —— `checkOpNoThrow` 在 API 19 / 30 / 31
各加过一个重载，写死签名换个系统版本就漏。

因为是在方法体入口就把结果塞进去，那段会抛异常的代码根本不会执行，
所以字符串重载和 int 重载都能覆盖。

## 用法

1. 装上 APK
2. LSPosed 里启用模块，作用域勾选 **Edge**（`com.microsoft.emmx`）
3. 强行停止 Edge，再重新打开
4. LSPosed 日志里应该出现：

   ```
   EdgeShortcutFix: 已 hook 5 个方法（com.microsoft.emmx）
   ```

   数字可能不是 5，取决于系统版本上有几个重载。

作用域里预置了 Edge 的四个通道：`com.microsoft.emmx`、`.beta`、`.dev`、`.canary`。

## 一个可调项

`Hook.java` 里的 `FORCE_ALL_OPS`：

- `true`（默认）：所有 AppOps 检查一律放行，按需求「一律返回 MODE_ALLOWED」
- `false`：只放行系统不认识的 op（`EdgeShortcutPermission` 这类厂商私货），
  相机 / 录音 / 定位这些系统真有的 op 原样透传

全放行的副作用：Edge 会以为自己已经拿到本来被拒的相机、麦克风权限，
于是不再弹系统授权框，等真去调用时在更底层再失败一次 —— 表现为
「点了没反应」而不是「弹框要权限」。觉得别扭就改成 `false`。

## 构建

CI 在 GitHub Actions 上跑，`ubuntu-latest` + JDK 17 + Gradle 9.6.0 + AGP 9.5.0，
`compileSdk 37`（Android 17）。签名用私有仓库 `lieqijun/keystore` 里的 `app.p12`。

Xposed API 不引第三方仓库：`xposed-api` 子模块里放了一份编译桩，
只有 `compileOnly` 可见，不打进 APK —— 运行时这几个类由 LSPosed 注入的
`XposedBridge.jar` 提供。

```
./gradlew :app:assembleRelease
```
