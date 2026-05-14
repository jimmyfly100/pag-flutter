# libpag 内部用 JNI 反射访问 org.libpag.* 下的类（如 TraceImage、PAGFile、PAGSurface 等）。
# R8 / ProGuard 看不到这些 Java 引用，会把类剪掉，release 包启动 PAG 时
# JNI 调 Runtime.loadLibrary -> JNI_OnLoad 里 FindClass 失败，进程直接 abort：
#   F/...: thread.cc:2677] No pending exception expected: java.lang.ClassNotFoundException: org.libpag.TraceImage
# 必须整包保留。
-keep class org.libpag.** { *; }
-keepclassmembers class org.libpag.** { *; }
-dontwarn org.libpag.**
