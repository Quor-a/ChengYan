# Keep kotlinx-serialization generated serializers
-keepclassmembers class com.seltran.mo.data.** {
    *** Companion;
}
-keepclasseswithmembers class com.seltran.mo.data.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.seltran.mo.**$$serializer { *; }

# 后台虚拟屏 / Shizuku AIDL：类名由 app_process 命令行与 ComponentName 以字符串指定，
# 一旦被 R8 改名或移除，建屏与特权服务立刻失效。
-keep class com.seltran.mo.shell.** { *; }
-keep class com.seltran.mo.ISeltranShellService { *; }
-keep class com.seltran.mo.ISeltranShellService$* { *; }
-keep class rikka.shizuku.** { *; }
