# AppWidgetProvider / Activity / Provider 由 Manifest 引用，R8 会自动保留。
# 这里只补两类容易出问题的规则。

# widget 回调用反射实例化 receiver，显式保留入口类
-keep class com.apd.mediawidget.UserVideoWidget { *; }
-keep class com.apd.mediawidget.WidgetConfigActivity { *; }
-keep class com.apd.mediawidget.MediaWidgetApp { *; }

# 旧 provider 通过反射按 API 版本调用 RemoteCompose 桥接类
-keep class com.apd.mediawidget.RemoteComposeWidgetHost { *; }

# Material 组件里有引用但没有直接调用的反射点
-keep class com.google.android.material.** { *; }
-dontwarn com.google.android.material.**

# 只保留行号，便于线上崩溃定位；不保留源码文件名
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
