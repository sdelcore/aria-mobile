# Keep Kotlin metadata for reflection
-keepattributes *Annotation*, Signature, Exception

# OkHttp
-dontwarn okhttp3.**
-dontwarn okio.**
-keep class okhttp3.** { *; }

# Kotlin Coroutines
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}

# Google Play Services
-keep class com.google.android.gms.** { *; }
-dontwarn com.google.android.gms.**

# MediaPipe
-keep class com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**

# Keep data classes for JSON parsing
-keep class com.aria.app.data.model.** { *; }

# Protobuf - keep all generated proto classes and their fields
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-keep class com.aria.app.pendant.proto.** { *; }
-keepclassmembers class * extends com.google.protobuf.GeneratedMessageLite {
    <fields>;
}

# JNA - required for lazysodium native library loading
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.Library { *; }
-keepclassmembers class * extends com.sun.jna.Structure {
    <fields>;
    <methods>;
}
-dontwarn com.sun.jna.**
-dontwarn java.awt.**

# Lazysodium
-keep class com.goterl.lazysodium.** { *; }
-dontwarn com.goterl.lazysodium.**
