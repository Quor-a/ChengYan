# Keep kotlinx-serialization generated serializers
-keepclassmembers class com.chengyan.app.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.chengyan.app.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.chengyan.app.**$$serializer { *; }

# 后台虚拟屏 / Shizuku AIDL：类名由 app_process 命令行与 ComponentName 以字符串指定，
# 一旦被 R8 改名或移除，建屏与特权服务立刻失效。
-keep class com.chengyan.app.shell.** { *; }
-keep class com.chengyan.app.IChengyanShellService { *; }
-keep class com.chengyan.app.IChengyanShellService$* { *; }
-keep class rikka.shizuku.** { *; }
