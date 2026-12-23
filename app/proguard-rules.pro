# OpenList Android ProGuard / R8 keep rules

# Keep line numbers & source files for clean crash diagnostics
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Kotlinx Serialization
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.openlist.android.**$$serializer { *; }
-keepclassmembers class com.openlist.android.** {
    *** Companion;
}
-keepclasseswithmembers class com.openlist.android.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# BouncyCastle (used for rclone crypt scrypt/XSalsa20-Poly1305/EME-AES)
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**

# Coil 3 + OkHttp network fetcher & service loaders
-keep class coil3.** { *; }
-keep class * implements coil3.util.ServiceLoaderComponentRegistry { *; }
-keep class * implements coil3.util.FetcherServiceLoaderTarget { *; }
-keep class * implements coil3.util.DecoderServiceLoaderTarget { *; }
-dontwarn okhttp3.**
-dontwarn okio.**

# AndroidX Media3 (ExoPlayer, HLS, Session, OkHttp DataSource)
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
