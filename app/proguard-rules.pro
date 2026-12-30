# Preserves basic components (Manifest classes)
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider

# GSON / JSON models — keep all fields of our own models and their serialized names
-keepattributes Signature
-keepattributes *Annotation*
-keep class com.ff.modmenu.pro.** { <fields>; <methods>; }
-keep class com.google.firebase.** { *; }
-keep class okhttp3.** { *; }

# OkHttp / Retrofit (if used)
-dontwarn okhttp3.**
-dontwarn okio.**

# Coroutines
-dontwarn kotlinx.coroutines.**

# Strip all Log statements
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int i(...);
    public static int w(...);
    public static int d(...);
    public static int e(...);
    public static int wtf(...);
}

# Strip System.out and System.err
-assumenosideeffects class java.io.PrintStream {
    public void print(...);
    public void println(...);
}

# Keep package structure and method names stable (no-crash priority)
-keepattributes SourceFile,LineNumberTable
-dontoptimize
