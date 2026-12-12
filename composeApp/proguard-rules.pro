# R8 规则：Ktor / OkHttp / kotlinx.serialization（反射与 ServiceLoader 相关）

# --- kotlinx.serialization ---
-keepattributes *Annotation*, InnerClasses, Signature, RuntimeVisibleAnnotations
-dontnote kotlinx.serialization.**
-keepclassmembers class **$$serializer { *; }
-keepclasseswithmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.pocketorca.bot.** {
    *** Companion;
}
-keepclasseswithmembers class com.pocketorca.bot.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep @kotlinx.serialization.Serializable class com.pocketorca.bot.** { *; }

# --- Ktor ---
-keep class io.ktor.client.engine.HttpClientEngineContainer { *; }
-keep class io.ktor.client.engine.** { *; }
-keep class io.ktor.serialization.** { *; }
-dontwarn io.ktor.**
-dontwarn org.slf4j.**
-dontwarn com.sun.**
-dontwarn javax.**

# --- OkHttp / Okio（含 Android 平台可选依赖）---
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn org.brotli.**
-dontwarn dalvik.**
-dontwarn android.**

# --- Kotlin ---
-dontwarn kotlin.**
-keepattributes SourceFile,LineNumberTable
