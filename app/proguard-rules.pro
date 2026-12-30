# ============================================================
# PDFAll-RK Release ProGuard / R8 Rules
# ============================================================

# Strip verbose, debug, and info logcat calls in release builds (keep Log.w / Log.e intact)
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Preserve annotations, generics metadata, and line numbers for diagnostics
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# PdfBox-Android, FontBox, CMap/Font resource loaders, and BouncyCastle (AES-256)
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class org.bouncycastle.** { *; }
-dontwarn com.tom_roush.**
-dontwarn org.bouncycastle.**
-dontwarn javax.xml.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn org.apache.commons.logging.**

# Room entities, DAOs, and generated implementations
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keepclassmembers class * {
    @androidx.room.* <methods>;
}
-dontwarn androidx.room.paging.**

# BiometricPrompt & crypto helpers
-keep class androidx.biometric.** { *; }
-dontwarn androidx.biometric.**

# Kotlin enums used in Navigation arguments & DataStore preferences
-keepclassmembers class * extends java.lang.Enum {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ExifInterface & DataStore / Protobuf
-keep class androidx.exifinterface.media.ExifInterface { *; }
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# ============================================================
# Rust / Mozilla UniFFI + JNA
# ============================================================
-keep class com.sun.jna.** { *; }
-keep class * implements com.sun.jna.** { *; }
-keep class uniffi.omnipdf_core.** { *; }
-dontwarn java.awt.**
-dontwarn com.sun.jna.**

# JNI native bridges for zero-copy DirectByteBuffer TIFF encoding, edge detection & bitmap ops
-keep class com.offlinepdf.app.data.engine.NativeTiffBridge { *; }
-keep class com.offlinepdf.app.data.engine.NativeEdgeBridge { *; }
-keep class com.offlinepdf.app.data.engine.NativeBitmapOpsBridge { *; }
-keep class com.offlinepdf.app.data.engine.NativePdfOpsBridge { *; }
-keep class com.offlinepdf.app.data.engine.NativePdfMetaBridge { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}
