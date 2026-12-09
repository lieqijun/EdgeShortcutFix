# 现在没开 minify（开了会改掉入口类名，模块直接失效）。
# 这几条留着，万一以后想开混淆，别把入口改掉。
-keep class com.lieqijun.edgeshortcutfix.Hook { *; }
-keep class com.lieqijun.edgeshortcutfix.MainActivity { *; }
-keep class io.github.libxposed.api.** { *; }
