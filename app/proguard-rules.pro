# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.

# Keep line numbers and original source file attributes for readable stack traces
-keepattributes SourceFile,LineNumberTable
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# Keep Gson models and serialization (fields/constructors only so R8 can shrink & optimize methods)
-keepclassmembers class * {
    @com.google.gson.annotations.SerializedName <fields>;
}
-keepclassmembers enum * { *; }
-keepclassmembers class com.danieldk.splatevpn.data.** {
    <fields>;
    <init>(...);
}

# Keep Room entities and DAOs (Room library ships its own consumer ProGuard rules)
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-keep @androidx.room.Dao interface * { *; }

# Keep JNI classes and native methods for SplateTunBridge (libsplatetun.so)
-keepclasseswithmembernames class * {
    native <methods>;
}
-keep class com.danieldk.splatevpn.vpn.SplateTunBridge { *; }
-keep class com.danieldk.splatevpn.vpn.SplateTunBridge$FlowIdentityResolver { *; }
-keepclassmembers class * implements com.danieldk.splatevpn.vpn.SplateTunBridge$FlowIdentityResolver {
    public java.lang.String resolve(int,java.lang.String,int,java.lang.String,int);
}
-keepclassmembers class com.danieldk.splatevpn.vpn.SplateTunBridge {
    private static native <methods>;
    public static native <methods>;
}

# Hilt ships its own consumer ProGuard rules; keep @HiltViewModel classes explicitly.
-keep @dagger.hilt.android.lifecycle.HiltViewModel class * extends androidx.lifecycle.ViewModel { *; }

# Keep custom exception class names readable in local anonymous error reports
-keepnames class com.danieldk.splatevpn.** extends java.lang.Throwable
