# Keep line numbers for readable crash reports.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# zstd-jni binds its native methods by JNI name and creates some classes from native code.
-keep class com.github.luben.zstd.** { *; }
-dontwarn com.github.luben.zstd.**

# OkHttp optional platform classes referenced reflectively.
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
