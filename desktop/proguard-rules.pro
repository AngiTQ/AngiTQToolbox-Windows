# AngiTQToolbox Windows Desktop ProGuard shrinking rules
# Removes ~11,000 unused material-icons-extended classes and unused transitive classes
# without obfuscating or breaking JNI, Compose runtime, Skiko, Coroutines, Zip4j, or EXIF.
-dontobfuscate
-dontoptimize
-dontwarn **

# Keep all application code, entry points, JNI bridges, and JNI callback models
-keep class com.angitq.toolbox.** { *; }

# Keep Kotlin Function interfaces (used as JNI progress callbacks) & Kotlin metadata
-keep interface kotlin.jvm.functions.** { *; }
-keep class kotlin.jvm.internal.** { *; }
-keep class kotlin.Metadata { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,LineNumberTable,SourceFile

# Keep Skiko / Skia native bindings & JNI callbacks
-keep class org.jetbrains.skiko.** { *; }
-keep class org.jetbrains.skia.** { *; }

# Keep Compose Desktop runtime, AWT/Swing integration, windowing, rendering, input & text
-keep class androidx.compose.runtime.** { *; }
-keep class androidx.compose.ui.awt.** { *; }
-keep class androidx.compose.ui.window.** { *; }
-keep class androidx.compose.ui.platform.** { *; }
-keep class androidx.compose.ui.graphics.** { *; }
-keep class androidx.compose.ui.input.** { *; }
-keep class androidx.compose.ui.text.** { *; }
-keep class androidx.compose.ui.res.** { *; }
-keep class androidx.compose.ui.scene.** { *; }
-keep class org.jetbrains.compose.resources.** { *; }

# Keep Kotlin Coroutines Swing MainDispatcher & ServiceLoader entries
-keep class kotlinx.coroutines.swing.** { *; }
-keep class kotlinx.coroutines.internal.MainDispatcherFactory { *; }
-keep class kotlinx.coroutines.CoroutineExceptionHandler { *; }
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# Keep Zip4j & Apache Commons Imaging JPEG/TIFF EXIF parsers
-keep class net.lingala.zip4j.** { *; }
-keep class org.apache.commons.imaging.formats.jpeg.** { *; }
-keep class org.apache.commons.imaging.formats.tiff.** { *; }
-keep class org.apache.commons.imaging.Imaging { *; }
-keep class org.apache.commons.imaging.ImageFormats { *; }
