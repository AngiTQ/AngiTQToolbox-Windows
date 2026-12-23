import org.jetbrains.compose.desktop.application.dsl.TargetFormat
import java.io.File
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

        // Cold-start JVM tuning for Windows x64 & ARM64:
        // - AppCDS (-Xshare:auto + app-cds.jsa) memory-maps thousands of pre-parsed Compose/Skiko/JDK classes
        // - -Dsun.java2d.d3d=false / noddraw skips legacy AWT Direct3D 9 (D3D9On12 on ARM64) without affecting Skiko D3D12
        // - -Xms64m avoids repeated initial heap expansions during first-frame composition
        jvmArgs += listOf(
            "-Xshare:auto",
            "-XX:SharedArchiveFile=\$APPDIR/app-cds.jsa",
            "-Xms64m",
            "-Dsun.java2d.d3d=false",
            "-Dsun.java2d.noddraw=true"
        )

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
            packageVersion = "2.0.11"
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
    if (tasks.names.contains("createReleaseDistributable")) {
        tasks.named("createReleaseDistributable").configure {
            doLast {
                val osName = System.getProperty("os.name", "").lowercase()
                if (!osName.contains("win")) return@doLast

                val appRoot = layout.buildDirectory.dir("compose/binaries/main-release/app/AngiTQToolbox").get().asFile
                val appDir = appRoot.resolve("app")
                val runtimeBinDir = appRoot.resolve("runtime/bin")
                val javaExe = runtimeBinDir.resolve("java.exe")
                val launcherExe = appRoot.resolve("AngiTQToolbox.exe")
                val cfgFile = appDir.resolve("AngiTQToolbox.cfg")
                val cdsArchiveFile = appDir.resolve("app-cds.jsa")
                if (!runtimeBinDir.exists() || !appDir.exists() || !cfgFile.exists()) {
                    logger.warn("Skipping AppCDS generation: missing runtimeBin/appDir/cfg under $appRoot")
                    return@doLast
                }

                // jpackage runs jlink with --strip-native-commands, so runtime/bin has jvm.dll & lib/modules
                // but omits java.exe. Temporarily stage the matching build JDK's java.exe into runtime/bin so
                // -Xshare:dump targets the EXACT jlinked runtime/lib/modules jimage, then delete java.exe afterward.
                val jdkBinDir = File(System.getProperty("java.home"), "bin")
                val hostJavaExe = jdkBinDir.resolve("java.exe")
                val stagedFiles = mutableListOf<File>()
                if (!javaExe.exists()) {
                    if (!hostJavaExe.exists()) {
                        logger.warn("Skipping AppCDS generation: host java.exe not found at $hostJavaExe")
                        return@doLast
                    }
                    hostJavaExe.copyTo(javaExe, overwrite = true)
                    stagedFiles.add(javaExe)
                    val hostJli = jdkBinDir.resolve("jli.dll")
                    val dstJli = runtimeBinDir.resolve("jli.dll")
                    if (!dstJli.exists() && hostJli.exists()) {
                        hostJli.copyTo(dstJli, overwrite = true)
                        stagedFiles.add(dstJli)
                    }
                }
                try {

                // Extract exact ordered classpath from jpackage's generated AngiTQToolbox.cfg
                // so -Xshare:dump matches runtime classpath 100% identically.
                val cfgLines = cfgFile.readLines()
                val cpEntries = cfgLines
                    .filter { it.startsWith("app.classpath=") }
                    .map { line ->
                        line.removePrefix("app.classpath=")
                            .replace("\$APPDIR", appDir.absolutePath)
                            .trim()
                    }
                    .filter { it.isNotEmpty() }
                val classpathArg = if (cpEntries.isNotEmpty()) {
                    cpEntries.joinToString(File.pathSeparator)
                } else {
                    appDir.listFiles { f -> f.isFile && f.extension.equals("jar", ignoreCase = true) }
                        ?.sortedBy { it.name }
                        ?.joinToString(File.pathSeparator) { it.absolutePath }
                        .orEmpty()
                }
                if (classpathArg.isBlank()) {
                    logger.warn("Skipping AppCDS generation: empty classpath in $cfgFile")
                    return@doLast
                }

                val cdsTmpDir = layout.buildDirectory.dir("tmp/appcds").get().asFile.apply { mkdirs() }
                val classListFile = cdsTmpDir.resolve("classes.lst")
                if (cdsArchiveFile.exists()) cdsArchiveFile.delete()

                logger.lifecycle("Generating JVM AppCDS class list for fast Windows cold start...")
                val listProc = ProcessBuilder(
                    javaExe.absolutePath,
                    "-Xms64m",
                    "-Dsun.java2d.d3d=false",
                    "-Dsun.java2d.noddraw=true",
                    "-XX:DumpLoadedClassList=${classListFile.absolutePath}",
                    "-cp", classpathArg,
                    "com.angitq.toolbox.desktop.MainKt",
                    "--cds-warmup"
                ).inheritIO().start()
                val listExit = listProc.waitFor()
                if (listExit != 0 || !classListFile.exists() || classListFile.length() == 0L) {
                    logger.warn("AppCDS class list generation exited with $listExit; continuing without app-cds.jsa")
                    return@doLast
                }

                logger.lifecycle("Dumping AppCDS shared archive -> ${cdsArchiveFile.name} (${classListFile.readLines().size} classes)...")
                val dumpProc = ProcessBuilder(
                    javaExe.absolutePath,
                    "-Xms64m",
                    "-Xshare:dump",
                    "-XX:SharedClassListFile=${classListFile.absolutePath}",
                    "-XX:SharedArchiveFile=${cdsArchiveFile.absolutePath}",
                    "-cp", classpathArg
                ).inheritIO().start()
                val dumpExit = dumpProc.waitFor()
                if (dumpExit != 0 || !cdsArchiveFile.exists() || cdsArchiveFile.length() == 0L) {
                    logger.warn("AppCDS archive dump exited with $dumpExit; cleaning up and continuing safely")
                    cdsArchiveFile.delete()
                    return@doLast
                }

                // Verify the generated AppCDS archive actually maps cleanly with -Xshare:on
                val verifyCdsProc = ProcessBuilder(
                    javaExe.absolutePath,
                    "-Xms64m",
                    "-Xshare:on",
                    "-XX:SharedArchiveFile=${cdsArchiveFile.absolutePath}",
                    "-Dsun.java2d.d3d=false",
                    "-Dsun.java2d.noddraw=true",
                    "-cp", classpathArg,
                    "com.angitq.toolbox.desktop.MainKt",
                    "--cds-verify"
                ).inheritIO().start()
                val verifyCdsExit = verifyCdsProc.waitFor()
                if (verifyCdsExit != 0) {
                    logger.warn("AppCDS -Xshare:on verification failed (exit=$verifyCdsExit); removing archive")
                    cdsArchiveFile.delete()
                    return@doLast
                }

                } finally {
                    stagedFiles.forEach { f -> runCatching { f.delete() } }
                }

                // Smoke-test the actual jpackage native launcher EXE with all jvmArgs from AngiTQToolbox.cfg
                if (launcherExe.exists()) {
                    val launchProc = ProcessBuilder(
                        launcherExe.absolutePath,
                        "--cds-verify"
                    ).inheritIO().start()
                    val launchExit = launchProc.waitFor()
                    if (launchExit != 0) {
                        throw GradleException("Native launcher smoke test (${launcherExe.name} --cds-verify) failed with exit code $launchExit")
                    }
                    logger.lifecycle("Verified native launcher + AppCDS OK: ${cdsArchiveFile.name} (${cdsArchiveFile.length()} bytes)")
                }
            }
        }
    }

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
                val outExe = dstDir.resolve("AngiTQToolbox-2.0.11.exe")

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
