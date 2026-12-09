# Edge 快捷方式修复 v1.0.0

LSPosed 模块。修 Edge 在 LineageOS / 类原生系统上「创建快捷方式权限被拒绝」。

## 问题

Edge 装 PWA / 建桌面快捷方式前，检测到厂商是 xiaomi / redmi 就会反射调

```java
AppOpsManager.checkOpNoThrow("EdgeShortcutPermission", uid, pkg)
```

只有返回 `MODE_ALLOWED` 才继续。`EdgeShortcutPermission` 是 MIUI 自己加的
AppOp，AOSP / LineageOS 框架里没有这条映射，客户端 `strOpToOp()` 查不到会抛
`IllegalArgumentException`，Edge 当成「拒绝」，于是弹提示并跳到一个包名为空
的应用详情页。

## 本版内容

- hook `AppOpsManager` 的 `checkOpNoThrow` / `unsafeCheckOpNoThrow` /
  `noteOpNoThrow` / `checkOp` / `noteOp` **全部重载**，但**只对
  `EdgeShortcutPermission` 这一个 op 放行**，其余 op 原样交给系统 ——
  相机、录音、定位照常走系统授权。
- 按方法名 hook，不写死参数表 —— 这几个方法在 API 19 / 30 / 31 各加过重载，
  写死签名换个系统版本就漏。
- 在方法体入口直接塞结果，原方法不执行，所以那段会抛异常的代码不会被走到。
- 只对 `com.microsoft.emmx` 前缀的包生效（Edge 的 stable / beta / dev / canary
  四个通道），作用域里已预置。
- 带一个说明页 + 自检，能看到模块有没有被注入。

## 安装

1. 装 APK
2. LSPosed 里启用模块，作用域勾选 Edge
3. 强行停止 Edge，重新打开
4. LSPosed 日志里应有 `EdgeShortcutFix: 已 hook N 个方法（com.microsoft.emmx）`

## 放行范围

只有 `EdgeShortcutPermission` 一个 op 被放行。要加别的 op，改 `Hook.java` 里的
`TARGET_OP` 重编译。op 名比较忽略大小写；如果 Edge 改成按 op 编号调用
（第一个参数是 int 的重载），判断不出是哪个 op，会原样透传，日志里会留一行提示。
