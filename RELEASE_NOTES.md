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
  `noteOpNoThrow` / `checkOp` / `noteOp` **全部重载**，但**只放行名字里带
  `shortcut` 的 op**（MIUI 上就是 `EdgeShortcutPermission` 这一个），其余 op
  原样交给系统 —— 相机、录音、定位照常走系统授权。
- 按方法名 hook，不写死参数表 —— 这几个方法在 API 19 / 30 / 31 各加过重载，
  写死签名换个系统版本就漏。
- 在方法体入口直接塞结果，原方法不执行，所以那段会抛异常的代码不会被走到。
- 只对 `com.microsoft.emmx` 前缀的包生效，作用域里已预置。
- 带一个说明页 + 自检，能看到模块有没有被注入。
- 日志会把 Edge 查询的「非系统 op」打出来，万一实际名字和预期不同，看日志就知道。

## 安装

1. 装 APK
2. LSPosed 里启用模块，**作用域手动勾选 Edge**（`scope.list` 只是建议值，
   LSPosed 只在首次注册模块时读一次，装过旧版本的话不会自动补上）
3. 强行停止 Edge，重新打开
4. LSPosed 日志里应有 `EdgeShortcutFix: 已 hook N 个方法（com.microsoft.emmx）`

## 放行范围

只放行名字里带 `shortcut` 的 op。要改关键字，动 `Hook.java` 里的 `OP_KEYWORD`
重编译。按 op 编号调用的重载判断不出是哪个 op，会原样透传并在日志里留一行提示。
