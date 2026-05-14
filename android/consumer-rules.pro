# libpag (com.tencent.tav:libpag) 内部通过 JNI 反射访问 org.libpag.* 下的类
# （TraceImage、PAGFile、PAGSurface、PAGLayer 等），R8/ProGuard 看不到这些 Java 引用，
# 会把类剪掉或混淆。release 包启动 PAG 时 JNI_OnLoad 里 FindClass 失败，进程直接 abort：
#   F/...: thread.cc:2677] No pending exception expected:
#     java.lang.ClassNotFoundException: org.libpag.TraceImage
# 这是 consumer-rules.pro，会被使用本插件的 App 自动合并到 R8 配置中，
# 用户不需要在自己的 proguard-rules.pro 里再写一次。
-keep class org.libpag.** { *; }
-keepclassmembers class org.libpag.** { *; }
-dontwarn org.libpag.**
