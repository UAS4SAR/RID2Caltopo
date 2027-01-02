# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile
-keep class org.ncssar.rid2caltopo.data.MediaMTXNative {
    public static void onMediaMtxLogLine(java.lang.String);
}
-keep class org.ncssar.rid2caltopo.data.MediaMTXNative {
    *;
}
-keepclasseswithmembers class * {
    native <methods>;
}

# FFmpeg JNI bridge relies on stable class/method names for native callbacks.
-keep class org.ncssar.rid2caltopo.video.ffmpeg.FfmpegBridge { *; }
-keep class org.ncssar.rid2caltopo.video.ffmpeg.FfmpegTelemetry { *; }

# The WebRTC SDK's native library resolves these Java entry points by name.
# Its published AAR does not include consumer R8 rules, so a minified release
# otherwise removes org.jni_zero.JniInit and crashes in JNI_OnLoad.
-keep class org.jni_zero.** { *; }
-keep class org.webrtc.** { *; }

# Eclipse Paho MQTT client — uses reflection internally; preserve all classes.
-keep class org.eclipse.paho.** { *; }

# JNA references desktop AWT types that are absent on Android. UniFFI loads the
# shared core through JNA, so a minified release must ignore those missing classes.
-dontwarn java.awt.**

-keep class org.ncssar.rid2caltopo.video.surface.SurfaceNative { *; }
-keep class org.opencv.** { *; }
-keep class org.ncssar.rid2caltopo.mapping.MappingSurfaceNative { *; }
-keep class * implements org.ncssar.rid2caltopo.mapping.MappingSurfaceNative$Progress { *; }

-keep class org.ncssar.rid2caltopo.mapping.MappingSurfaceNative$Reconstruction { *; }
-keep class org.ncssar.rid2caltopo.mapping.MappingSurfaceNative$OrthoFill { *; }
-keep class * implements org.ncssar.rid2caltopo.mapping.MappingSurfaceNative$StageProgress { *; }

-keep interface org.ncssar.rid2caltopo.mapping.MappingSurfaceNative$StageProgress { *; }

# Map Coverage persistence uses Gson reflection on these models. Keep their names,
# fields and constructors so release JSON uses the canonical keys (debug and release
# builds must read each other's coverage and archive files).
-keep class org.ncssar.rid2caltopo.coverage.MapCoverageArchiveEntry { *; }
-keep class org.ncssar.rid2caltopo.coverage.MapCoverageCell { *; }
-keep class org.ncssar.rid2caltopo.coverage.MapCoverageGrid$Stored { *; }
-keep class org.ncssar.rid2caltopo.coverage.MapCoverageGrid$StoredCell { *; }
-keepclassmembers class org.ncssar.rid2caltopo.coverage.** {
    @com.google.gson.annotations.SerializedName <fields>;
}
