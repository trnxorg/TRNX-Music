# JNA JNI dispatcher looks up classes and members by original names
-keep class com.sun.jna.** { *; }

# Native bridge interface methods resolved by name
-keep interface io.github.audiz.core.JnaYandexLib {
    <methods>;
}

# JNA desktop AWT helpers are not present on Android
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window

# ExtraFieldUtils constructs the registered ZIP fields by reflection when yt-dlp
# unpacks its runtime on the first launch of a minified build.
-keep,allowobfuscation class org.apache.commons.compress.archivers.zip.** implements org.apache.commons.compress.archivers.zip.ZipExtraField {
    public <init>();
}
