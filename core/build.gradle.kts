import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zip4j)
    implementation(libs.commons.imaging)
    testImplementation(libs.junit)
}

tasks.named<Test>("test") {
    doFirst {
        val osName = System.getProperty("os.name", "").lowercase()
        if (osName.contains("win")) {
            val arch = System.getProperty("os.arch", "").lowercase().let {
                if (it.contains("aarch64") || it.contains("arm64")) "arm64" else "x64"
            }
            val prebuiltGz = rootProject.file("native/prebuilt/ffmpeg-$arch.exe.gz")
            if (prebuiltGz.exists()) {
                val targetDir = rootProject.file("desktop/resources/windows-$arch")
                targetDir.mkdirs()
                val targetExe = targetDir.resolve("ffmpeg.exe")
                GZIPInputStream(FileInputStream(prebuiltGz)).use { input ->
                    FileOutputStream(targetExe).use { output -> input.copyTo(output) }
                }
                logger.lifecycle("Installed custom minimal static FFmpeg ($arch, ${targetExe.length()} bytes) for :core:test")
            }
        }
    }
}
