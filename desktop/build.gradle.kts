import org.jetbrains.compose.desktop.application.dsl.TargetFormat

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":core"))
    implementation(compose.desktop.currentOs)
    implementation(compose.material3)
    implementation(compose.materialIconsExtended)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.swing)
}

compose.desktop {
    application {
        mainClass = "com.angitq.toolbox.desktop.MainKt"

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "AngiTQToolbox"
            packageVersion = "2.0.3"
            description = "AngiTQToolbox Windows Desktop v2.0 - Full LiquidGlass Suite with Archive Split, Camouflage, Image Confusion, Bili Merge, EzConvert, EXIF, App Manager & APK Analyzer"
            vendor = "AngiTQ"
            copyright = "Copyright (c) 2026 AngiTQ"

            includeAllModules = false
            modules(
                "java.desktop",
                "java.logging",
                "java.naming",
                "java.xml",
                "jdk.crypto.ec",
                "jdk.unsupported"
            )

            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))

            windows {
                menuGroup = "AngiTQToolbox"
                shortcut = true
                dirChooser = true
                perUserInstall = true
                iconFile.set(project.file("icons/app_icon.ico"))
                upgradeUuid = "A8D4C92E-6F31-4B7A-9C12-8E4B52F9A103"
            }
        }
    }
}
