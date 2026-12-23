import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream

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

        buildTypes.release.proguard {
            version.set("7.10.0")
            isEnabled.set(true)
            optimize.set(false)
            obfuscate.set(false)
            configurationFiles.from(project.file("proguard-rules.pro"))
        }

        nativeDistributions {
            targetFormats(TargetFormat.Exe, TargetFormat.Msi)
            packageName = "AngiTQToolbox"
            packageVersion = "2.0.10"
            description = "AngiTQToolbox Windows Desktop v2.0 - Full LiquidGlass Suite with Archive Split, Camouflage, Image Confusion, Bili Merge, EzConvert, EXIF, App Manager & APK Analyzer"
            vendor = "AngiTQ"
            copyright = "Copyright (c) 2026 AngiTQ"

            includeAllModules = false
            modules(
                "java.desktop",
                "java.logging",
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

val prepareSlimmedWindowsResources by tasks.registering {
    description = "Installs custom minimal static ffmpeg.exe and strips dead ffprobe.exe before packaging"
    doLast {
        val osName = System.getProperty("os.name", "").lowercase()
        if (!osName.contains("win")) return@doLast
        val arch = System.getProperty("os.arch", "").lowercase().let {
            if (it.contains("aarch64") || it.contains("arm64")) "arm64" else "x64"
        }
        val resDir = project.file("resources/windows-$arch")
        resDir.mkdirs()

        val minimalFfmpegGz = rootProject.file("native/prebuilt/ffmpeg-$arch.exe.gz")
        if (minimalFfmpegGz.exists()) {
            val dstFfmpeg = resDir.resolve("ffmpeg.exe")
            GZIPInputStream(FileInputStream(minimalFfmpegGz)).use { input ->
                FileOutputStream(dstFfmpeg).use { output -> input.copyTo(output) }
            }
            logger.lifecycle("Bundling custom minimal static ffmpeg.exe ($arch): ${dstFfmpeg.length()} bytes")
        }

        val ffprobeFile = resDir.resolve("ffprobe.exe")
        if (arch == "x64") {
            if (ffprobeFile.exists()) {
                ffprobeFile.delete()
                logger.lifecycle("Removed unused ffprobe.exe from windows-x64 resources")
            }
        } else {
            val shimGz = rootProject.file("native/prebuilt/ffprobe-arm64-shim.exe.gz")
            if (shimGz.exists()) {
                GZIPInputStream(FileInputStream(shimGz)).use { input ->
                    FileOutputStream(ffprobeFile).use { output -> input.copyTo(output) }
                }
                logger.lifecycle("Replaced unused 96MB ffprobe.exe with ${ffprobeFile.length()}-byte ARM64 PE shim")
            } else if (ffprobeFile.exists()) {
                ffprobeFile.delete()
            }
        }
    }
}

afterEvaluate {
    tasks.matching {
        it.name.contains("AppResources", ignoreCase = true) ||
            it.name == "createReleaseDistributable" ||
            it.name == "packageReleaseExe"
    }.configureEach {
        dependsOn(prepareSlimmedWindowsResources)
    }

    // Redirect standard createDistributable / packageExe tasks to ProGuard-shrunk release tasks
    // so both local build-windows.bat and GitHub Actions automatically ship slimmed release packages.
    if (tasks.names.contains("createReleaseDistributable") && tasks.names.contains("createDistributable")) {
        val releaseDist = tasks.named("createReleaseDistributable")
        tasks.named("createDistributable").configure {
            dependsOn(releaseDist)
            actions.clear()
            doLast {
                val src = layout.buildDirectory.dir("compose/binaries/main-release/app").get().asFile
                val dst = layout.buildDirectory.dir("compose/binaries/main/app").get().asFile
                if (dst.exists()) dst.deleteRecursively()
                src.copyRecursively(dst, overwrite = true)
                logger.lifecycle("Mirrored ProGuard-shrunk distributable from $src -> $dst")
            }
        }
    }

    if (tasks.names.contains("createReleaseDistributable") && tasks.names.contains("packageExe")) {
        val releaseDist = tasks.named("createReleaseDistributable")
        tasks.named("packageExe").configure {
            dependsOn(releaseDist)
            actions.clear()
            doLast {
                val appDir = layout.buildDirectory.dir("compose/binaries/main-release/app/AngiTQToolbox").get().asFile
                val dstDir = layout.buildDirectory.dir("compose/binaries/main/exe").get().asFile
                if (dstDir.exists()) dstDir.deleteRecursively()
                dstDir.mkdirs()

                val stubExe = rootProject.file("native/build/Release/AngiTQSetup.exe")
                val packerExe = rootProject.file("native/build/Release/AngiTQPacker.exe")
                val outExe = dstDir.resolve("AngiTQToolbox-2.0.10.exe")

                if (!stubExe.exists() || !packerExe.exists()) {
                    throw GradleException(
                        "Missing native LiquidGlass installer binaries (AngiTQSetup.exe / AngiTQPacker.exe) in native/build/Release. " +
                            "Build native CMake targets first."
                    )
                }

                logger.lifecycle("Packing LiquidGlass Chinese Installer (LZMA2 solid): $appDir -> $outExe")
                val packProc = ProcessBuilder(
                    packerExe.absolutePath,
                    stubExe.absolutePath,
                    appDir.absolutePath,
                    outExe.absolutePath
                ).inheritIO().start()
                val packExit = packProc.waitFor()
                if (packExit != 0 || !outExe.exists()) {
                    throw GradleException("AngiTQPacker.exe failed with exit code $packExit")
                }

                logger.lifecycle("Verifying LiquidGlass installer payload integrity (--verify-payload)...")
                val verifyProc = ProcessBuilder(
                    outExe.absolutePath,
                    "--verify-payload"
                ).inheritIO().start()
                val verifyExit = verifyProc.waitFor()
                if (verifyExit != 0) {
                    throw GradleException("LiquidGlass installer self-verification failed with exit code $verifyExit")
                }
                logger.lifecycle("Verified LiquidGlass Chinese Installer OK: ${outExe.name} (${outExe.length()} bytes)")
            }
        }
    }
}
