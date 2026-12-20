package com.angitq.toolbox.core

import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.DisguisedArchiveDetector
import com.angitq.toolbox.core.archive.SplitArchiveNameUtils
import com.angitq.toolbox.core.archive.ZipEnginePreference
import com.angitq.toolbox.core.archive.NativeArchiveBridge
import com.angitq.toolbox.core.archive.FileDetector
import com.angitq.toolbox.core.archive.SplitSizeUnit
import com.angitq.toolbox.core.archive.ZipSplitMode
import com.angitq.toolbox.core.tools.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

class CoreEnginesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pkwareModifiedSuffixSplitZip_zeroRenameExtract_and_batchCorrect() {
        val srcDir = tempFolder.newFolder("src")
        val payload = File(srcDir, "large_data.bin")
        val rng = Random(42L)
        val bytes = ByteArray(220 * 1024).also { rng.nextBytes(it) }
        payload.writeBytes(bytes)

        val splitDir = tempFolder.newFolder("split")
        val zipTarget = File(splitDir, "123.zip")

        ArchiveEngine.compressArchive(
            sourceFiles = listOf(payload),
            destFile = zipTarget,
            format = "zip",
            volumeSizeBytes = 70 * 1024L,
            zipSplitMode = ZipSplitMode.PKWARE
        )

        val z01 = File(splitDir, "123.z01")
        val z02 = File(splitDir, "123.z02")
        assertTrue("Expected 123.z01", z01.exists())
        assertTrue("Expected 123.z02", z02.exists())
        assertTrue("Expected 123.zip", zipTarget.exists())

        val modifiedZ01 = File(splitDir, "123.z01zx")
        assertTrue(z01.renameTo(modifiedZ01))

        val plan = ArchiveEngine.planBatchCorrection(listOf(modifiedZ01, z02, zipTarget))
        assertEquals(1, plan.size)
        assertEquals("123.z01", plan.first().targetName)

        val outDir = tempFolder.newFolder("out")
        ArchiveEngine.extractArchive(modifiedZ01, outDir)
        val extracted = File(outDir, "large_data.bin")
        assertTrue("Expected extracted large_data.bin", extracted.exists())
        assertArrayEquals(bytes, extracted.readBytes())
    }

    @Test
    fun numberedSplitZip_and_customDecimalSplitSize_roundTrip() {
        // Verify custom decimal split size parser
        assertEquals(1536L * 1024L * 1024L, ArchiveEngine.parseCustomSplitSizeBytes("1.5", SplitSizeUnit.GB))
        assertEquals(65536L, ArchiveEngine.parseCustomSplitSizeBytes("64", SplitSizeUnit.KB))
        assertEquals(65536L, ArchiveEngine.parseCustomSplitSizeBytes("10", SplitSizeUnit.KB)) // Clamped to 64KB minimum
        assertEquals(0L, ArchiveEngine.parseCustomSplitSizeBytes("abc", SplitSizeUnit.MB))

        // Verify ZIP NUMBERED (.zip.001 / .zip.002 / .zip.003) creation & extraction
        val srcDir = tempFolder.newFolder("num_src")
        val payload = File(srcDir, "numbered_payload.bin")
        val rng = Random(99L)
        val bytes = ByteArray(210 * 1024).also { rng.nextBytes(it) }
        payload.writeBytes(bytes)

        val splitDir = tempFolder.newFolder("num_split")
        val zipTarget = File(splitDir, "bundle.zip")

        ArchiveEngine.compressArchive(
            sourceFiles = listOf(payload),
            destFile = zipTarget,
            format = "zip",
            volumeSizeBytes = 70 * 1024L,
            zipSplitMode = ZipSplitMode.NUMBERED
        )

        val vol1 = File(splitDir, "bundle.zip.001")
        val vol2 = File(splitDir, "bundle.zip.002")
        val vol3 = File(splitDir, "bundle.zip.003")
        assertTrue("Expected bundle.zip.001", vol1.exists())
        assertTrue("Expected bundle.zip.002", vol2.exists())
        assertTrue("Expected bundle.zip.003", vol3.exists())

        val outDir = tempFolder.newFolder("num_out")
        ArchiveEngine.extractArchive(vol1, outDir)
        val extracted = File(outDir, "numbered_payload.bin")
        assertTrue("Expected extracted numbered_payload.bin", extracted.exists())
        assertArrayEquals(bytes, extracted.readBytes())
    }

    @Test
    fun allSixImageConfusionAlgorithms_roundTripLossless() {
        val w = 64
        val h = 64
        val original = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val rng = Random(12345L)
        val origPixels = IntArray(w * h) { (0xFF shl 24) or (rng.nextInt(0xFFFFFF)) }
        original.setRGB(0, 0, w, h, origPixels, 0, w)

        for (algo in ConfusionAlgorithm.entries) {
            val encrypted = ImageConfusionEngine.processImage(original, algo, algo.defaultKey, decrypt = false)
            val encPixels = IntArray(encrypted.width * encrypted.height)
            encrypted.getRGB(0, 0, encrypted.width, encrypted.height, encPixels, 0, encrypted.width)
            assertFalse("Encrypted image for $algo must differ from original", origPixels.contentEquals(encPixels))

            val decrypted = ImageConfusionEngine.processImage(encrypted, algo, algo.defaultKey, decrypt = true)
            val decPixels = IntArray(decrypted.width * decrypted.height)
            decrypted.getRGB(0, 0, decrypted.width, decrypted.height, decPixels, 0, decrypted.width)
            assertArrayEquals("Round-trip failed for $algo", origPixels, decPixels)
        }
    }

    @Test
    fun fileCamouflage_polyglotZip7zRar_directAppend_and_probe() {
        val work = tempFolder.newFolder("camo")
        val coverPng = File(work, "cover.png")
        val img = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        ImageIO.write(img, "png", coverPng)

        // 1. Existing ZIP direct append + probe + restore
        val existingZip = File(work, "payload.zip")
        java.util.zip.ZipOutputStream(existingZip.outputStream()).use { zos ->
            zos.putNextEntry(java.util.zip.ZipEntry("secret_note.txt"))
            zos.write("Hello AngiTQ Windows Desktop 2026!".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val disguisedZip = File(work, "disguised_zip.png")
        FileCamouflageEngine.createPolyglotFromExistingArchive(
            coverFile = coverPng,
            archiveFile = existingZip,
            outputFile = disguisedZip,
            expectedFormat = "zip"
        )
        val probeZip = FileCamouflageEngine.probeFile(disguisedZip)
        assertTrue(
            "Expected EmbeddedArchive(zip, ${coverPng.length()}), got $probeZip",
            probeZip is CamouflageProbe.EmbeddedArchive && probeZip.format == "zip" && probeZip.offset == coverPng.length()
        )
        val outZip = tempFolder.newFolder("camo_out_zip")
        FileCamouflageEngine.restoreDisguisedFile(disguisedZip, outZip)
        assertEquals("Hello AngiTQ Windows Desktop 2026!", File(outZip, "secret_note.txt").readText(Charsets.UTF_8))

        // 2. Existing 7Z (valid 32-byte StartHeader with CRC32) direct append + probe
        val header7z = ByteArray(32).apply {
            this[0] = 0x37; this[1] = 0x7A; this[2] = 0xBC.toByte()
            this[3] = 0xAF.toByte(); this[4] = 0x27; this[5] = 0x1C
            this[6] = 0x00; this[7] = 0x04
            val hBuf = this
            val crc = java.util.zip.CRC32().apply { update(hBuf, 12, 20) }.value
            this[8] = (crc and 0xFF).toByte()
            this[9] = ((crc ushr 8) and 0xFF).toByte()
            this[10] = ((crc ushr 16) and 0xFF).toByte()
            this[11] = ((crc ushr 24) and 0xFF).toByte()
        }
        val fake7z = File(work, "payload.7z").apply { writeBytes(header7z + ByteArray(32)) }
        val disguised7z = File(work, "disguised_7z.png")
        FileCamouflageEngine.createPolyglotFromExistingArchive(
            coverFile = coverPng,
            archiveFile = fake7z,
            outputFile = disguised7z,
            expectedFormat = "7z"
        )
        val probe7z = FileCamouflageEngine.probeFile(disguised7z)
        assertTrue(
            "Expected EmbeddedArchive(7z, ${coverPng.length()}), got $probe7z",
            probe7z is CamouflageProbe.EmbeddedArchive && probe7z.format == "7z" && probe7z.offset == coverPng.length()
        )

        // 3. Official RAR5 (encrypted -hp HeaderType=4) direct append + probe
        val rar5Bytes = byteArrayOf(
            0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, // RAR5 signature
            0x11, 0x22, 0x33, 0x44,                         // HeaderCRC
            0x08,                                           // HeaderSize vint = 8
            0x04                                            // HeaderType = 4 (Archive encryption header)
        ) + ByteArray(32)
        val fakeRar5 = File(work, "payload.rar").apply { writeBytes(rar5Bytes) }
        val disguisedRar = File(work, "disguised_rar.png")
        FileCamouflageEngine.createPolyglotFromExistingArchive(
            coverFile = coverPng,
            archiveFile = fakeRar5,
            outputFile = disguisedRar,
            expectedFormat = "rar"
        )
        val probeRar = FileCamouflageEngine.probeFile(disguisedRar)
        assertTrue(
            "Expected EmbeddedArchive(rar, ${coverPng.length()}), got $probeRar",
            probeRar is CamouflageProbe.EmbeddedArchive && probeRar.format == "rar" && probeRar.offset == coverPng.length()
        )

        // 4. Strict validation: passing ZIP in RAR mode must be rejected
        val mismatchRejected = runCatching {
            FileCamouflageEngine.createPolyglotFromExistingArchive(
                coverFile = coverPng,
                archiveFile = existingZip,
                outputFile = File(work, "should_fail.png"),
                expectedFormat = "rar"
            )
        }.exceptionOrNull()
        assertTrue("Expected IllegalArgumentException for format mismatch", mismatchRejected is IllegalArgumentException)
    }

    @Test
    fun biliMergeEngine_scansAndroidAndPcCaches_and_strips9ByteZeroHeader() {
        val root = tempFolder.newFolder("bili_root")
        val androidDir = File(root, "android_ep1").apply { mkdirs() }
        File(androidDir, "entry.json").writeText("""{"title":"测试番剧","page_data":{"part":"第1话"}}""", Charsets.UTF_8)
        val q80 = File(androidDir, "80").apply { mkdirs() }
        val fakeMp4Payload = byteArrayOf(
            0x00, 0x00, 0x00, 0x18,
            'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(),
            'i'.code.toByte(), 's'.code.toByte(), 'o'.code.toByte(), 'm'.code.toByte(),
            0x00, 0x00, 0x02, 0x00, 0x01, 0x02, 0x03, 0x04
        )
        File(q80, "video.m4s").writeBytes(fakeMp4Payload)
        File(q80, "audio.m4s").writeBytes(fakeMp4Payload)

        val pcDir = File(root, "pc_ep2").apply { mkdirs() }
        File(pcDir, "videoInfo.json").writeText("""{"title":"PC端4K教程","groupTitle":"合集A"}""", Charsets.UTF_8)
        val obfuscated = "000000000".toByteArray(Charsets.US_ASCII) + fakeMp4Payload
        val pcVideo = File(pcDir, "123456-1-30080.m4s").apply { writeBytes(obfuscated + ByteArray(256)) }
        File(pcDir, "123456-1-30280.m4s").writeBytes(obfuscated)

        val scanned = BiliMergeEngine.scanBiliCaches(root)
        assertEquals(2, scanned.size)
        val androidTask = scanned.first { it.kind == BiliCacheKind.ANDROID_ENTRY }
        val pcTask = scanned.first { it.kind == BiliCacheKind.PC_CLIENT }

        assertEquals("测试番剧", androidTask.title)
        assertEquals("第1话", androidTask.subTitle)
        assertEquals("PC端4K教程", pcTask.title)
        assertEquals("合集A", pcTask.subTitle)
        assertEquals("123456-1-30080.m4s", pcTask.videoFile.name)
        assertEquals("123456-1-30280.m4s", pcTask.audioFile?.name)

        val cleaned = File(tempFolder.root, "cleaned_video.m4s")
        assertTrue(BiliMergeEngine.cleanM4sToFile(pcVideo, cleaned))
        val cleanedBytes = cleaned.readBytes()
        assertEquals(obfuscated.size + 256 - 9, cleanedBytes.size)
        assertEquals('f'.code.toByte(), cleanedBytes[4])
        assertEquals('t'.code.toByte(), cleanedBytes[5])
        assertEquals('y'.code.toByte(), cleanedBytes[6])
        assertEquals('p'.code.toByte(), cleanedBytes[7])
        assertNotEquals('0'.code.toByte(), cleanedBytes[0])
    }

    @Test
    fun batchRenameEngine_twoPhaseSwap_and_undo() {
        val dir = tempFolder.newFolder("rename_dir")
        val f1 = File(dir, "clip_1.txt").apply { writeText("A") }
        val f2 = File(dir, "clip_2.txt").apply { writeText("B") }
        val rule = BatchRenameRule(template = "video_{num:3}", startIndex = 1, step = 1)
        val previews = BatchRenameEngine.preview(listOf(f1, f2), rule)
        assertEquals("video_001.txt", previews[0].targetName)
        assertEquals("video_002.txt", previews[1].targetName)

        val done = BatchRenameEngine.execute(previews)
        assertEquals(2, done.size)
        assertTrue(File(dir, "video_001.txt").exists())
        assertEquals("B", File(dir, "video_002.txt").readText())

        val undone = BatchRenameEngine.undo(done)
        assertEquals(2, undone)
        assertTrue(f1.exists())
        assertEquals("A", f1.readText())
    }

    @Test
    fun exifToolEngine_losslessJpegWriteReadStrip() {
        val dir = tempFolder.newFolder("exif_dir")
        val jpg = File(dir, "sample.jpg")
        val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_RGB)
        ImageIO.write(img, "jpg", jpg)

        assertTrue(
            ExifToolEngine.editJpegExif(
                file = jpg,
                dateTimeOriginal = "2026:12:14 10:20:30",
                make = "AngiTQCam",
                model = "DesktopPro",
                software = "AngiTQToolbox"
            )
        )
        val s1 = ExifToolEngine.readSummary(jpg)
        assertEquals(16, s1.width)
        assertEquals(16, s1.height)
        assertEquals("2026:12:14 10:20:30", s1.dateTimeOriginal)
        assertEquals("AngiTQCam", s1.make)
        assertEquals("DesktopPro", s1.model)

        assertTrue(ExifToolEngine.stripAllExif(jpg))
        val s2 = ExifToolEngine.readSummary(jpg)
        assertEquals("", s2.make)
    }

    @Test
    fun fileOperationsEngine_conflictCopy_and_hexChunkReader() {
        val srcDir = tempFolder.newFolder("fo_src")
        val dstDir = tempFolder.newFolder("fo_dst")
        val f = File(srcDir, "note.txt").apply { writeText("Hello Hex Viewer!", Charsets.UTF_8) }
        File(dstDir, "note.txt").writeText("Old Content", Charsets.UTF_8)

        val (ok, skipped) = FileOperationsEngine.copyOrMoveItems(
            sources = listOf(f),
            destDir = dstDir,
            isMove = false,
            strategy = ConflictStrategy.RENAME
        )
        assertEquals(1, ok)
        assertEquals(0, skipped)
        assertTrue(File(dstDir, "note (1).txt").exists())

        val chunk = FileOperationsEngine.readFileChunk(f, 0L, 64)
        val hex = FileOperationsEngine.formatHexDump(chunk, 0L)
        assertTrue(hex.contains("48 65 6C 6C 6F"))
    }

    @Test
    fun apkAnalyzerEngine_handlesMinimalZipApkGracefully() {
        val dir = tempFolder.newFolder("apk_dir")
        val apk = File(dir, "demo.apk")
        ZipOutputStream(apk.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("classes.dex"))
            zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0A))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("lib/arm64-v8a/libnative.so"))
            zos.write(byteArrayOf(0x7F, 0x45, 0x4C, 0x46))
            zos.closeEntry()
        }
        val res = ApkAnalyzerEngine.analyze(apk)
        assertEquals("APK", res.bundleType)
        assertEquals(1, res.dexCount)
        assertEquals(listOf("arm64-v8a"), res.abis)
        assertEquals(64, res.fileSha256.length)
    }

    @Test
    fun windowsAppManagerEngine_parsesRegQueryAndListsInstalledAppsOnWindows() {
        val sample = listOf(
            "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\DemoApp",
            "    DisplayName    REG_SZ    AngiTQ Demo Software",
            "    DisplayVersion    REG_SZ    2.0.1",
            "    Publisher    REG_SZ    AngiTQ",
            "    InstallLocation    REG_SZ    C:\\Program Files\\AngiTQ",
            "    UninstallString    REG_SZ    \"C:\\Program Files\\AngiTQ\\uninstall.exe\"",
            "    EstimatedSize    REG_DWORD    0x400",
            "    InstallDate    REG_SZ    20261214",
            "",
            "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\HiddenSysComp",
            "    DisplayName    REG_SZ    Internal System Component",
            "    SystemComponent    REG_DWORD    0x1",
            ""
        )
        val parsed = WindowsAppManagerEngine.parseRegQueryOutput(sample, "系统 64位")
        assertEquals(1, parsed.size)
        assertEquals("AngiTQ Demo Software", parsed[0].displayName)
        assertEquals("2.0.1", parsed[0].version)
        assertEquals("AngiTQ", parsed[0].publisher)
        assertEquals(1024L, parsed[0].estimatedSizeKb)
        assertEquals("2026-12-14", parsed[0].installDate)

        if (WindowsAppManagerEngine.isWindows) {
            val installed = WindowsAppManagerEngine.listInstalledApps()
            assertTrue("Expected WindowsAppManagerEngine.listInstalledApps() to find installed Windows software", installed.isNotEmpty())
        }
    }

    @Test
    fun fileOperationsEngine_deleteItems_reportsProgress() {
        val root = tempFolder.newFolder("del_progress_test")
        val sub = File(root, "sub").apply { mkdirs() }
        File(root, "a.txt").writeText("a")
        File(sub, "b.txt").writeText("b")
        File(sub, "c.txt").writeText("c")

        val progressValues = mutableListOf<Float>()
        val deleted = FileOperationsEngine.deleteItems(
            files = listOf(root),
            permanent = true,
            onProgress = { p, _ -> progressValues.add(p) }
        )
        assertEquals(1, deleted)
        assertTrue(!root.exists())
        assertTrue(progressValues.isNotEmpty())
        assertTrue(progressValues.last() >= 0.99f)
    }

    @Test
    fun fileOperationsEngine_detectPasteConflicts_sameDirAndCrossDir() {
        val dirA = tempFolder.newFolder("conflict_a")
        val dirB = tempFolder.newFolder("conflict_b")
        val fileA = File(dirA, "doc.txt").apply { writeText("new-content") }
        val existingB = File(dirB, "doc.txt").apply { writeText("old-content") }

        val sameRes = FileOperationsEngine.detectPasteConflicts(listOf(fileA), dirA)
        assertTrue(sameRes.hasConflicts)
        assertTrue(sameRes.hasSamePathConflict)
        assertEquals(1, sameRes.totalConflicts)

        val (okRename, skipRename) = FileOperationsEngine.copyOrMoveItems(listOf(fileA), dirA, isMove = false, strategy = ConflictStrategy.RENAME)
        assertEquals(1, okRename)
        assertEquals(0, skipRename)
        assertTrue(File(dirA, "doc (1).txt").exists())

        val (okSameSkip, skipSame) = FileOperationsEngine.copyOrMoveItems(listOf(fileA), dirA, isMove = false, strategy = ConflictStrategy.OVERWRITE)
        assertEquals(0, okSameSkip)
        assertEquals(1, skipSame)
        assertTrue(fileA.exists())

        val crossRes = FileOperationsEngine.detectPasteConflicts(listOf(fileA), dirB)
        assertTrue(crossRes.hasConflicts)
        assertEquals(1, crossRes.totalConflicts)

        val (okSkip, skipped) = FileOperationsEngine.copyOrMoveItems(listOf(fileA), dirB, isMove = false, strategy = ConflictStrategy.SKIP)
        assertEquals(0, okSkip)
        assertEquals(1, skipped)
        assertEquals("old-content", existingB.readText())

        val (okRenB, _) = FileOperationsEngine.copyOrMoveItems(listOf(fileA), dirB, isMove = false, strategy = ConflictStrategy.RENAME)
        assertEquals(1, okRenB)
        assertEquals("new-content", File(dirB, "doc (1).txt").readText())
        assertEquals("old-content", existingB.readText())

        val (okOver, _) = FileOperationsEngine.copyOrMoveItems(listOf(fileA), dirB, isMove = false, strategy = ConflictStrategy.OVERWRITE)
        assertEquals(1, okOver)
        assertEquals("new-content", existingB.readText())
    }

    @Test
    fun archiveEngine_extractConflictStrategies_renameSkipOverwrite() {
        val workDir = tempFolder.newFolder("arc_conflict")
        val zipFile = File(workDir, "sample.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("hello.txt"))
            zos.write("archive-version".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("sub/extra.txt"))
            zos.write("extra-data".toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }

        val destDir = tempFolder.newFolder("arc_dest")
        val existingHello = File(destDir, "hello.txt").apply { writeText("existing-version") }

        val check = ArchiveEngine.detectExtractConflicts(zipFile, destDir)
        assertTrue(check.hasConflicts)
        assertEquals(1, check.totalConflicts)
        assertTrue(check.conflictNames.contains("hello.txt"))

        val skipStats = ArchiveEngine.extractArchiveWithStrategy(zipFile, destDir, conflictStrategy = ConflictStrategy.SKIP)
        assertEquals(1, skipStats.skippedCount)
        assertEquals(1, skipStats.movedCount)
        assertEquals("existing-version", existingHello.readText())
        assertEquals("extra-data", File(destDir, "sub/extra.txt").readText())

        val renameStats = ArchiveEngine.extractArchiveWithStrategy(zipFile, destDir, conflictStrategy = ConflictStrategy.RENAME)
        assertEquals(2, renameStats.renamedCount)
        assertEquals("existing-version", existingHello.readText())
        assertEquals("archive-version", File(destDir, "hello (1).txt").readText())

        ArchiveEngine.extractArchiveWithStrategy(zipFile, destDir, conflictStrategy = ConflictStrategy.OVERWRITE)
        assertEquals("archive-version", existingHello.readText())
    }

    @Test
    fun windowsAppManager_parsesDisplayIconAndSpecs() {
        val spec1 = WindowsAppManagerEngine.parseDisplayIconSpec("\"C:\\Program Files\\MyApp\\app.exe\",0")
        assertNotNull(spec1)
        assertEquals("C:\\Program Files\\MyApp\\app.exe", spec1!!.first)
        assertEquals(0, spec1.second)

        val spec2 = WindowsAppManagerEngine.parseDisplayIconSpec("C:\\Tools\\demo.exe,-101")
        assertNotNull(spec2)
        assertEquals("C:\\Tools\\demo.exe", spec2!!.first)
        assertEquals(-101, spec2.second)

        val spec3 = WindowsAppManagerEngine.parseDisplayIconSpec("D:\\Icons\\brand.ico")
        assertNotNull(spec3)
        assertEquals("D:\\Icons\\brand.ico", spec3!!.first)
        assertEquals(0, spec3.second)

        val sampleReg = listOf(
            "HKEY_LOCAL_MACHINE\\SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Uninstall\\SampleApp",
            "    DisplayName    REG_SZ    Sample Windows Tool",
            "    DisplayVersion    REG_SZ    3.2.1",
            "    Publisher    REG_SZ    AngiTQ Lab",
            "    DisplayIcon    REG_SZ    \"C:\\Program Files\\Sample\\sample.exe\",0",
            "    InstallLocation    REG_SZ    C:\\Program Files\\Sample",
            ""
        )
        val parsed = WindowsAppManagerEngine.parseRegQueryOutput(sampleReg, "本机 (64位)")
        assertEquals(1, parsed.size)
        assertEquals("Sample Windows Tool", parsed[0].displayName)
        assertEquals("\"C:\\Program Files\\Sample\\sample.exe\",0", parsed[0].displayIcon)
    }

    @Test
    fun archiveEngine_manySmallFilesProgress_isMonotonicAndComplete() {
        val workDir = tempFolder.newFolder("many_small_zip")
        val zipFile = File(workDir, "many_small.zip")
        ZipOutputStream(zipFile.outputStream()).use { zos ->
            for (i in 1..40) {
                zos.putNextEntry(ZipEntry("folder/file_%02d.txt".format(i)))
                zos.write("Small payload content #$i for smooth progress verification.".toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }

        val destDir = tempFolder.newFolder("many_small_out")
        val observed = mutableListOf<Float>()
        ArchiveEngine.extractArchive(zipFile, destDir, onProgress = { p, _ ->
            observed.add(p)
        })
        assertEquals(40, File(destDir, "folder").listFiles()?.size ?: 0)
        assertTrue("Should emit progress updates", observed.isNotEmpty())
        assertEquals(1.0f, observed.last(), 0.01f)
        for (i in 1 until observed.size) {
            assertTrue(
                "Progress must be monotonic: ${observed[i - 1]} -> ${observed[i]}",
                observed[i] >= observed[i - 1] - 0.0001f
            )
        }
    }

    @Test
    fun windowsAppManager_resolvesNestedSubdirAndRelativeDisplayIcon() {
        val appRoot = tempFolder.newFolder("ElectronSampleApp")
        val verDir = File(appRoot, "app-2.4.1").apply { mkdirs() }
        val mainExe = File(verDir, "SampleNote.exe").apply { writeBytes(ByteArray(4096) { 1 }) }
        val relIco = File(appRoot, "brand.ico").apply { writeBytes(ByteArray(512) { 2 }) }

        // Relative DisplayIcon should resolve against InstallLocation
        val appWithRel = InstalledWindowsApp(
            displayName = "SampleNote 2.4.1 (64-bit)",
            version = "2.4.1",
            publisher = "AngiTQ",
            installDate = "2026-12-15",
            estimatedSizeKb = 10240,
            installLocation = appRoot.absolutePath,
            uninstallString = "",
            quietUninstallString = "",
            scope = "当前用户",
            displayIcon = "brand.ico"
        )
        val cands1 = WindowsAppManagerEngine.resolveIconCandidates(appWithRel)
        assertTrue(cands1.any { it.first.absolutePath == relIco.absolutePath })

        // Missing DisplayIcon should discover nested app-2.4.1/SampleNote.exe at depth 1
        val appNoDisplayIcon = appWithRel.copy(displayIcon = "")
        val cands2 = WindowsAppManagerEngine.resolveIconCandidates(appNoDisplayIcon)
        assertTrue(cands2.any { it.first.absolutePath == mainExe.absolutePath })
        assertEquals("samplenote", WindowsAppManagerEngine.normalizeAppName("SampleNote 2.4.1 (64-bit)"))
    }

    @Test
    fun archiveEngine_alignsAll10AndroidFormatsAndOutputNaming() {
        assertEquals(
            listOf("zip", "7z", "tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim"),
            ArchiveEngine.SUPPORTED_COMPRESS_FORMATS
        )
        val outDir = tempFolder.newFolder("naming_out")
        val singleTxt = File(outDir, "report.txt").apply { writeText("hello") }
        val secondTxt = File(outDir, "extra.txt").apply { writeText("world") }
        val folder = File(outDir, "sub").apply { mkdirs() }

        // Single regular file keeps original extension for stream formats
        assertEquals("report.txt.gz", ArchiveEngine.resolveCompressOutputFile(outDir, "report", "gz", listOf(singleTxt)).name)
        assertEquals("report.txt.bz2", ArchiveEngine.resolveCompressOutputFile(outDir, "report", "bz2", listOf(singleTxt)).name)
        assertEquals("report.txt.xz", ArchiveEngine.resolveCompressOutputFile(outDir, "report", "xz", listOf(singleTxt)).name)

        // Multiple files or directory auto-upgrades gz/bz2/xz to .tar.gz / .tar.bz2 / .tar.xz
        assertEquals("bundle.tar.gz", ArchiveEngine.resolveCompressOutputFile(outDir, "bundle", "gz", listOf(singleTxt, secondTxt)).name)
        assertEquals("sub.tar.bz2", ArchiveEngine.resolveCompressOutputFile(outDir, "sub", "bz2", listOf(folder)).name)
        assertEquals("sub.tar.xz", ArchiveEngine.resolveCompressOutputFile(outDir, "sub", "xz", listOf(folder)).name)

        // Compound TAR formats never duplicate .tar
        assertEquals("pkg.tar.gz", ArchiveEngine.resolveCompressOutputFile(outDir, "pkg", "tar.gz", listOf(singleTxt)).name)
        assertEquals("pkg.tar.gz", ArchiveEngine.resolveCompressOutputFile(outDir, "pkg.tar", "tar.gz", listOf(singleTxt)).name)
        assertEquals("pkg.tar.bz2", ArchiveEngine.resolveCompressOutputFile(outDir, "pkg", "tar.bz2", listOf(singleTxt)).name)
        assertEquals("pkg.tar.xz", ArchiveEngine.resolveCompressOutputFile(outDir, "pkg", "tar.xz", listOf(singleTxt)).name)
        assertEquals("pkg.wim", ArchiveEngine.resolveCompressOutputFile(outDir, "pkg", "wim", listOf(singleTxt)).name)
    }

    @Test
    fun archiveEngine_compressAndExtractAll10AndroidFormatsEndToEnd() {
        val srcRoot = tempFolder.newFolder("all10_src")
        val singleFile = File(srcRoot, "hello.txt").apply {
            writeText("AngiTQ Toolbox v2.0.5 native 10-format alignment test content! ".repeat(200))
        }
        val nestedDir = File(srcRoot, "docs").apply { mkdirs() }
        File(nestedDir, "readme.md").apply {
            writeText("# AngiTQ Windows Desktop\nMulti-file archive verification.\n".repeat(80))
        }
        val outDir = tempFolder.newFolder("all10_out")

        // Always test pure-JVM / native-capable single-file gz & zip regardless of host OS
        val singleGz = ArchiveEngine.resolveCompressOutputFile(outDir, "hello", "gz", listOf(singleFile))
        ArchiveEngine.compressArchive(listOf(singleFile), singleGz, format = "gz", level = 5)
        assertTrue("Single-file GZ should exist and be non-empty", singleGz.exists() && singleGz.length() > 20L)
        val singleGzOut = tempFolder.newFolder("extract_single_gz")
        ArchiveEngine.extractArchive(singleGz, singleGzOut)
        val restoredGz = singleGzOut.walkTopDown().firstOrNull { it.isFile }
        assertNotNull("Extracted single GZ file should exist", restoredGz)
        assertEquals(singleFile.readText(), restoredGz!!.readText())

        // On Windows CI (both x64 and ARM64), native unrar-jni.dll MUST be loaded and pass ALL 10 formats!
        if (!NativeArchiveBridge.isNativeLoaded) {
            return
        }

        // 1. Direct native GzHandler check (proves GzHandler.cpp is linked and no ClassFactory error occurs!)
        val directGz = File(outDir, "direct_native.txt.gz")
        val gzNativeOk = NativeArchiveBridge.compressNative(
            libPath = NativeArchiveBridge.loadedLibraryPath,
            sourcePaths = arrayOf(singleFile.absolutePath),
            destPath = directGz.absolutePath,
            password = "",
            level = 5,
            dictSize = 0,
            solid = false,
            formatName = "gz",
            volumeSize = 0L,
            methodAlgo = "",
            onProgress = null
        )
        assertTrue("Native GzHandler compressNative must succeed without ClassFactory error", gzNativeOk)
        assertTrue("Native GZ archive must be non-empty", directGz.exists() && directGz.length() > 20L)

        // 2. Single-file stream formats: gz, bz2, xz
        for (fmt in listOf("gz", "bz2", "xz")) {
            val dest = ArchiveEngine.resolveCompressOutputFile(outDir, "single_$fmt", fmt, listOf(singleFile))
            ArchiveEngine.compressArchive(listOf(singleFile), dest, format = fmt, level = 5)
            assertTrue("Single-file $fmt should exist", dest.exists() && dest.length() > 20L)
            val extDir = tempFolder.newFolder("ext_single_$fmt")
            ArchiveEngine.extractArchive(dest, extDir)
            val extracted = extDir.walkTopDown().firstOrNull { it.isFile }
            assertNotNull("Extracted file for single $fmt should exist", extracted)
            assertEquals("Content mismatch for single $fmt", singleFile.readText(), extracted!!.readText())
        }

        // 3. Multi-file + directory formats: zip, 7z, tar, tar.gz, tar.bz2, tar.xz, gz (auto tar.gz), bz2 (auto tar.bz2), xz (auto tar.xz), wim
        val multiSources = listOf(singleFile, nestedDir)
        for (fmt in ArchiveEngine.SUPPORTED_COMPRESS_FORMATS) {
            val safeTag = fmt.replace(".", "_")
            val dest = ArchiveEngine.resolveCompressOutputFile(outDir, "multi_$safeTag", fmt, multiSources)
            ArchiveEngine.compressArchive(multiSources, dest, format = fmt, level = 5)
            assertTrue("Multi-file $fmt archive (${dest.name}) should exist", dest.exists() && dest.length() > 20L)
            val extDir = tempFolder.newFolder("ext_multi_$safeTag")
            ArchiveEngine.extractArchive(dest, extDir)
            val restoredHello = extDir.walkTopDown().firstOrNull { it.isFile && it.name == "hello.txt" }
            val restoredReadme = extDir.walkTopDown().firstOrNull { it.isFile && it.name == "readme.md" }
            assertNotNull("hello.txt missing after extracting $fmt (${dest.name})", restoredHello)
            assertNotNull("readme.md missing after extracting $fmt (${dest.name})", restoredReadme)
            assertEquals("hello.txt mismatch for $fmt", singleFile.readText(), restoredHello!!.readText())
            assertEquals("readme.md mismatch for $fmt", File(nestedDir, "readme.md").readText(), restoredReadme!!.readText())
        }
    }

    @Test
    fun archiveEngine_resolveExtractSubfolderDir_allFormatsAndCollisions() {
        val dir = tempFolder.newFolder("subfolder_resolve")
        val cases = listOf(
            "demo.tar" to "demo",
            "demo.tar.gz" to "demo",
            "demo.tar.bz2" to "demo",
            "demo.tar.xz" to "demo",
            "demo.tgz" to "demo",
            "demo.tbz2" to "demo",
            "demo.txz" to "demo",
            "report.txt.gz" to "report.txt",
            "report.txt.bz2" to "report.txt",
            "report.txt.xz" to "report.txt",
            "backup.wim" to "backup",
            "pack.7z" to "pack",
            "pack.zip" to "pack",
            "split.tar.gz.001" to "split"
        )
        for ((archiveName, expectedSub) in cases) {
            val f = File(dir, archiveName).apply { writeBytes(byteArrayOf(1, 2, 3)) }
            assertEquals("Wrong subfolder name for $archiveName", expectedSub, ArchiveEngine.resolveExtractSubfolderName(f))
            val resolved = ArchiveEngine.resolveExtractSubfolderDir(f, dir)
            assertNotEquals("Subfolder must never equal archive file itself for $archiveName", f.absolutePath, resolved.absolutePath)
            assertFalse("Resolved subfolder must not collide with an existing regular file", resolved.exists() && resolved.isFile)
        }

        // Collision check: report.txt already exists as a regular file alongside report.txt.gz
        val existingTxt = File(dir, "report.txt").apply { writeText("original") }
        val gzArchive = File(dir, "report.txt.gz")
        val resolvedNoCollision = ArchiveEngine.resolveExtractSubfolderDir(gzArchive, dir)
        assertNotEquals(existingTxt.absolutePath, resolvedNoCollision.absolutePath)
        assertEquals("report", resolvedNoCollision.name)

        // If "report" also exists as a regular file, fall back to "report.txt_extracted"
        File(dir, "report").writeText("collision")
        val resolvedSecondFallback = ArchiveEngine.resolveExtractSubfolderDir(gzArchive, dir)
        assertEquals("report.txt_extracted", resolvedSecondFallback.name)
    }

    @Test
    fun archiveEngine_extractToSameParentSubfolder_all8PreviouslyFailingFormats() {
        val srcRoot = tempFolder.newFolder("sub_src")
        val singleFile = File(srcRoot, "sample.txt").apply {
            writeText("Subfolder extraction regression check for TAR/GZ/BZ2/XZ/WIM! ".repeat(60))
        }
        val nestedDir = File(srcRoot, "notes").apply { mkdirs() }
        File(nestedDir, "info.txt").writeText("Nested subfolder test payload.")

        // Always verify single-file GZ extracted into same-parent subfolder (reproduces file collision too)
        val gzWork = tempFolder.newFolder("sub_work_gz_jvm")
        val gzArchive = ArchiveEngine.resolveCompressOutputFile(gzWork, "sample", "gz", listOf(singleFile))
        ArchiveEngine.compressArchive(listOf(singleFile), gzArchive, format = "gz", level = 5)
        // Put original sample.txt right next to sample.txt.gz to verify collision safety!
        File(gzWork, "sample.txt").writeText("existing sibling file")
        val gzSub = ArchiveEngine.resolveExtractSubfolderDir(gzArchive, gzWork)
        assertEquals("sample", gzSub.name)
        ArchiveEngine.extractArchive(gzArchive, gzSub)
        val restoredJvmGz = gzSub.walkTopDown().firstOrNull { it.isFile }
        assertNotNull("Extracted single GZ inside sibling subfolder should exist", restoredJvmGz)
        assertEquals(singleFile.readText(), restoredJvmGz!!.readText())

        if (!NativeArchiveBridge.isNativeLoaded) {
            return
        }

        val formats = listOf("tar", "tar.gz", "tar.bz2", "tar.xz", "gz", "bz2", "xz", "wim")
        for (fmt in formats) {
            val tag = fmt.replace(".", "_")
            val workDir = tempFolder.newFolder("sub_work_$tag")
            val sources = if (fmt in listOf("gz", "bz2", "xz")) listOf(singleFile) else listOf(singleFile, nestedDir)
            val archive = ArchiveEngine.resolveCompressOutputFile(workDir, "pkg_$tag", fmt, sources)
            ArchiveEngine.compressArchive(sources, archive, format = fmt, level = 5)
            assertTrue("Archive ${archive.name} should exist", archive.exists() && archive.length() > 16L)

            val subDest = ArchiveEngine.resolveExtractSubfolderDir(archive, workDir)
            assertNotEquals("Subfolder path must differ from archive path for $fmt", archive.absolutePath, subDest.absolutePath)
            ArchiveEngine.extractArchive(archive, subDest)
            assertTrue("Subfolder should be created for $fmt", subDest.exists() && subDest.isDirectory)
            val extractedFile = subDest.walkTopDown().firstOrNull { it.isFile && it.readText() == singleFile.readText() }
            assertNotNull("Expected extracted file inside ${subDest.absolutePath} for $fmt", extractedFile)
        }
    }

    @Test
    fun appSettingsStore_commonPasswordBookAndMemoryRoundTrip() {
        val origCommon = AppSettingsStore.getSavedCommonPasswords()
        val origRemember = AppSettingsStore.isRememberDecompressPassword()
        val origPwd = AppSettingsStore.getSavedDecompressPassword()
        try {
            AppSettingsStore.clearSavedCommonPasswords()
            assertTrue(AppSettingsStore.getSavedCommonPasswords().isEmpty())

            AppSettingsStore.saveCommonPassword("alpha123")
            AppSettingsStore.saveCommonPassword("beta456")
            AppSettingsStore.saveCommonPassword("alpha123") // MRU dedup moves to front
            assertEquals(listOf("alpha123", "beta456"), AppSettingsStore.getSavedCommonPasswords())

            AppSettingsStore.deleteCommonPassword("alpha123")
            assertEquals(listOf("beta456"), AppSettingsStore.getSavedCommonPasswords())

            AppSettingsStore.setDecompressPasswordMemory(true, "secret#2026")
            assertTrue(AppSettingsStore.isRememberDecompressPassword())
            assertEquals("secret#2026", AppSettingsStore.getSavedDecompressPassword())

            AppSettingsStore.setDecompressPasswordMemory(false, "")
            assertFalse(AppSettingsStore.isRememberDecompressPassword())
            assertEquals("", AppSettingsStore.getSavedDecompressPassword())
        } finally {
            AppSettingsStore.clearSavedCommonPasswords()
            origCommon.asReversed().forEach { AppSettingsStore.saveCommonPassword(it) }
            AppSettingsStore.setDecompressPasswordMemory(origRemember, origPwd)
        }
    }

    @Test
    fun videoThumbnailEngine_recognizesFormats_and_extractsCachedThumbnail() {
        val dir = tempFolder.newFolder("vthumb_test")
        val mp4 = File(dir, "clip.mp4").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        val mkv = File(dir, "movie.mkv").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        val mov = File(dir, "cam.MOV").apply { writeBytes(byteArrayOf(0, 1, 2, 3)) }
        val txt = File(dir, "notes.txt").apply { writeText("hello") }
        assertTrue(VideoThumbnailEngine.isVideoFile(mp4))
        assertTrue(VideoThumbnailEngine.isVideoFile(mkv))
        assertTrue(VideoThumbnailEngine.isVideoFile(mov))
        assertFalse(VideoThumbnailEngine.isVideoFile(txt))

        // Corrupt 4-byte dummy video should safely return null without throwing
        assertNull(VideoThumbnailEngine.extractVideoThumbnail(mp4, maxDim = 180))

        // When FFmpeg is available (always true on Windows x64 & ARM64 CI with bundled ffmpeg.exe),
        // synthesize a real 2-second MP4 and verify end-to-end thumbnail extraction + disk cache!
        val ffmpeg = FfmpegLocator.findFfmpeg()
        if (ffmpeg != null) {
            val realMp4 = File(dir, "real_sample.mp4")
            val genProc = ProcessBuilder(
                ffmpeg, "-hide_banner", "-loglevel", "error", "-y",
                "-f", "lavfi", "-i", "testsrc=duration=2:size=320x180:rate=15",
                "-c:v", "mpeg4", "-q:v", "5", realMp4.absolutePath
            ).redirectErrorStream(true).start()
            val exitCode = genProc.waitFor()
            if (exitCode == 0 && realMp4.exists() && realMp4.length() > 1000L) {
                val cacheFile = VideoThumbnailEngine.getCacheFile(realMp4)
                if (cacheFile.exists()) cacheFile.delete()
                try {
                    val thumb = VideoThumbnailEngine.extractVideoThumbnail(realMp4, maxDim = 180)
                    assertNotNull("Video thumbnail should be extracted for valid MP4", thumb)
                    assertTrue("Thumbnail width should be positive and <= 180", thumb!!.width in 1..180)
                    assertTrue("Thumbnail height should be positive and <= 180", thumb.height in 1..180)
                    assertTrue("Disk thumbnail cache file should be written", cacheFile.exists() && cacheFile.length() > 128L)

                    // Second call should hit disk cache immediately
                    val cachedThumb = VideoThumbnailEngine.extractVideoThumbnail(realMp4, maxDim = 112)
                    assertNotNull("Cached video thumbnail should load cleanly", cachedThumb)
                    assertTrue("Scaled cached thumbnail should respect maxDim=112", maxOf(cachedThumb!!.width, cachedThumb.height) <= 112)
                } finally {
                    if (cacheFile.exists()) cacheFile.delete()
                }
            }
        }
    }

    @Test
    fun testDefaultArchiveNamingMatchesAndroid() {
        val dir = java.nio.file.Files.createTempDirectory("angitq_naming_test").toFile()
        try {
            val singleFile = File(dir, "quarterly_report.pdf").apply { writeText("pdf") }
            val singleFolder = File(dir, "VacationPhotos").apply { mkdirs() }
            val secondFile = File(dir, "notes.txt").apply { writeText("notes") }

            assertEquals("quarterly_report", ArchiveEngine.resolveDefaultArchiveBaseName(listOf(singleFile)))
            assertEquals("VacationPhotos", ArchiveEngine.resolveDefaultArchiveBaseName(listOf(singleFolder)))

            val fixedDate = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).parse("2026-12-16")!!
            assertEquals("20261216", ArchiveEngine.resolveDefaultArchiveBaseName(listOf(singleFile, secondFile), fixedDate))
            assertEquals("20261216", ArchiveEngine.resolveDefaultArchiveBaseName(listOf(singleFile, singleFolder), fixedDate))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testBatchDecompressFailureQuarantineAndPasswordDetection() {
        val dir = java.nio.file.Files.createTempDirectory("angitq_batch_quarantine").toFile()
        try {
            assertTrue(ArchiveEngine.isPasswordRelatedError(IllegalStateException("Wrong password for archive")))
            assertTrue(ArchiveEngine.isPasswordRelatedError(IllegalStateException("Data Error in encrypted file")))
            assertFalse(ArchiveEngine.isPasswordRelatedError(IllegalStateException("Disk full")))

            val part1 = File(dir, "demo.7z.001").apply { writeBytes(ByteArray(64) { 1 }) }
            val part2 = File(dir, "demo.7z.002").apply { writeBytes(ByteArray(64) { 2 }) }
            val failedDir = File(dir, "批量解压失败存档")

            val moved = ArchiveEngine.moveArchiveToDirectory(part1, failedDir)
            assertEquals(2, moved.size)
            assertFalse(part1.exists())
            assertFalse(part2.exists())
            assertTrue(File(failedDir, "demo.7z.001").exists())
            assertTrue(File(failedDir, "demo.7z.002").exists())

            val partialDir = File(dir, "partial_out").apply { mkdirs() }
            File(partialDir, "half_written.bin").writeText("partial")
            ArchiveEngine.cleanupFailedExtraction(partialDir, existedInitially = false, initialSnapshot = emptySet())
            assertFalse(partialDir.exists())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testNonZipFormatsNeverHijackedIntoZip4jDuringBatchDecompress() {
        val dir = java.nio.file.Files.createTempDirectory("angitq_nonzip_batch").toFile()
        try {
            // Create a genuine inner ZIP payload to simulate archiving a .zip/.apk inside TAR/WIM/GZ/BZ2/XZ
            val innerZip = File(dir, "inner.zip")
            val sampleTxt = File(dir, "hello.txt").apply { writeText("hello angitq batch extract") }
            ArchiveEngine.compressArchive(
                sourceFiles = listOf(sampleTxt),
                destFile = innerZip,
                format = "zip",
                zipEnginePreference = ZipEnginePreference.ZIP4J
            )
            val innerZipBytes = innerZip.readBytes()

            // Helper to build a valid 512-byte TAR header (both POSIX ustar and V7 checksum-only)
            fun makeTarBytes(entryName: String, payload: ByteArray, withUstar: Boolean): ByteArray {
                val hdr = ByteArray(512)
                val nameBytes = entryName.toByteArray(Charsets.UTF_8)
                System.arraycopy(nameBytes, 0, hdr, 0, minOf(nameBytes.size, 100))
                "0000644\u0000".toByteArray().copyInto(hdr, 100)
                "0000000\u0000".toByteArray().copyInto(hdr, 108)
                "0000000\u0000".toByteArray().copyInto(hdr, 116)
                String.format(java.util.Locale.ROOT, "%011o\u0000", payload.size).toByteArray().copyInto(hdr, 124)
                "00000000000\u0000".toByteArray().copyInto(hdr, 136)
                for (i in 148..155) hdr[i] = ' '.code.toByte()
                hdr[156] = '0'.code.toByte()
                if (withUstar) {
                    "ustar\u000000".toByteArray().copyInto(hdr, 257)
                }
                val sum = hdr.sumOf { (it.toInt() and 0xFF).toLong() }
                String.format(java.util.Locale.ROOT, "%06o\u0000 ", sum).toByteArray().copyInto(hdr, 148)
                val paddedLen = ((payload.size + 511) / 512) * 512
                val out = ByteArray(512 + paddedLen + 1024)
                System.arraycopy(hdr, 0, out, 0, 512)
                System.arraycopy(payload, 0, out, 512, payload.size)
                return out
            }

            // 1. TAR (POSIX ustar AND V7 checksum-only) containing an embedded ZIP verbatim:
            val tarUstar = File(dir, "demo.tar").apply { writeBytes(makeTarBytes("inner.zip", innerZipBytes, true)) }
            val tarV7 = File(dir, "backup.zip.tar").apply { writeBytes(makeTarBytes("inner.zip", innerZipBytes, false)) }
            assertEquals("tar", FileDetector.detectExtension(tarUstar))
            assertEquals("tar", FileDetector.detectExtension(tarV7))
            assertNull("POSIX TAR containing ZIP must NOT be detected as disguised ZIP", DisguisedArchiveDetector.detectEmbeddedArchive(tarUstar))
            assertNull("V7 TAR containing ZIP must NOT be detected as disguised ZIP", DisguisedArchiveDetector.detectEmbeddedArchive(tarV7))

            // 2. WIM containing embedded ZIP bytes & named backup.zip.wim:
            val wimHeader = byteArrayOf(0x4D, 0x53, 0x57, 0x49, 0x4D, 0x00, 0x00, 0x00) + ByteArray(200) + innerZipBytes
            val wimFile = File(dir, "backup.zip.wim").apply { writeBytes(wimHeader) }
            assertEquals("wim", FileDetector.detectExtension(wimFile))
            assertEquals("backup.zip.wim", SplitArchiveNameUtils.normalizeArchiveFileName(wimFile.name))
            assertNull("WIM containing ZIP must NOT be detected as disguised ZIP", DisguisedArchiveDetector.detectEmbeddedArchive(wimFile))

            // 3. GZ, BZ2, XZ, TAR.GZ, TAR.BZ2, TAR.XZ with ".zip." in their stem & alongside a sibling .zip:
            val gzFile = File(dir, "backup.zip.gz")
            java.util.zip.GZIPOutputStream(gzFile.outputStream()).use { it.write(innerZipBytes) }
            val tarGzFile = File(dir, "backup.zip.tar.gz")
            java.util.zip.GZIPOutputStream(tarGzFile.outputStream()).use { it.write(makeTarBytes("hello.txt", "abc".toByteArray(), true)) }
            val bz2File = File(dir, "backup.zip.bz2").apply {
                writeBytes(byteArrayOf(0x42, 0x5A, 0x68, 0x39, 0x31, 0x41, 0x59, 0x26) + ByteArray(64) + innerZipBytes)
            }
            val tarBz2File = File(dir, "backup.zip.tar.bz2").apply { writeBytes(bz2File.readBytes()) }
            val xzFile = File(dir, "backup.zip.xz").apply {
                writeBytes(byteArrayOf(0xFD.toByte(), 0x37, 0x7A, 0x58, 0x5A, 0x00) + ByteArray(64) + innerZipBytes)
            }
            val tarXzFile = File(dir, "backup.zip.tar.xz").apply { writeBytes(xzFile.readBytes()) }
            File(dir, "backup.zip").apply { writeBytes(innerZipBytes) }

            val expectedFormats = listOf(
                tarUstar to "tar",
                tarV7 to "tar",
                tarGzFile to "gz",
                tarBz2File to "bz2",
                tarXzFile to "xz",
                gzFile to "gz",
                bz2File to "bz2",
                xzFile to "xz",
                wimFile to "wim"
            )
            for ((f, expectedFmt) in expectedFormats) {
                assertNull("Genuine ${f.name} must not trigger DisguisedArchiveDetector", DisguisedArchiveDetector.detectEmbeddedArchive(f))
                val parts = ArchiveEngine.findSplitParts(f)
                assertEquals("Standalone ${f.name} must have exactly 1 split part", 1, parts.size)
                assertEquals(f.absolutePath, parts.first().absolutePath)
                assertFalse("Standalone ${f.name} must never be flagged as secondary split part", ArchiveEngine.isSecondarySplitPart(f))
                assertEquals("Format mismatch for ${f.name}", expectedFmt, ArchiveEngine.detectEffectiveArchiveFormat(f, parts))
            }

            // 4. End-to-end batch extraction of .gz (containing inner.zip!) into both independent subfolder and shared existing folder:
            val subDest = ArchiveEngine.resolveExtractSubfolderDir(gzFile, dir)
            ArchiveEngine.extractArchiveWithStrategy(gzFile, subDest, conflictStrategy = ConflictStrategy.RENAME)
            val extractedInSub = subDest.listFiles()?.firstOrNull { it.isFile }
            assertNotNull("GZ extracted into independent subfolder should produce output file", extractedInSub)
            assertArrayEquals(innerZipBytes, extractedInSub!!.readBytes())

            val sharedDest = File(dir, "2026-12-16").apply { mkdirs() }
            File(sharedDest, "existing.txt").writeText("keep")
            ArchiveEngine.extractArchiveWithStrategy(gzFile, sharedDest, conflictStrategy = ConflictStrategy.RENAME)
            val extractedInShared = sharedDest.listFiles()?.firstOrNull { it.name == "backup.zip" }
            assertNotNull("GZ extracted into shared existing folder should produce backup.zip", extractedInShared)
            assertArrayEquals(innerZipBytes, extractedInShared!!.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun testMinimalBundledFfmpegCodecsAndFilters() {
        val ffmpeg = FfmpegLocator.findFfmpeg() ?: return
        val dir = java.nio.file.Files.createTempDirectory("angitq_minimal_ffmpeg_test").toFile()
        try {
            fun runFf(label: String, vararg args: String) {
                val cmd = listOf(ffmpeg, "-hide_banner", "-loglevel", "error", "-y") + args.toList()
                val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
                val out = proc.inputStream.bufferedReader().readText()
                val code = proc.waitFor()
                assertEquals("FFmpeg [$label] failed: $out", 0, code)
            }

            // 1. H.264 + AAC -> MP4 (+faststart)
            val mp4 = File(dir, "sample_h264.mp4")
            runFf(
                "H.264/AAC MP4",
                "-f", "lavfi", "-i", "testsrc=duration=1:size=320x180:rate=15",
                "-f", "lavfi", "-i", "anullsrc=r=44100:cl=stereo",
                "-t", "1", "-c:v", "libx264", "-crf", "26", "-pix_fmt", "yuv420p",
                "-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart", mp4.absolutePath
            )
            assertTrue("MP4 output must be non-empty", mp4.exists() && mp4.length() > 1024L)

            // 2. Media probe via ffmpeg -i (without ffprobe.exe)
            val probe = EzConvertEngine.probeMedia(mp4, ffmpeg)
            assertEquals(320, probe.width)
            assertEquals(180, probe.height)
            assertTrue("Probe should detect duration > 0", probe.durationSec > 0.5)

            // 3. H.265 -> MKV
            val mkv = File(dir, "sample_h265.mkv")
            runFf("H.265 MKV", "-i", mp4.absolutePath, "-c:v", "libx265", "-crf", "28", "-pix_fmt", "yuv420p", "-c:a", "aac", mkv.absolutePath)
            assertTrue("MKV output must be non-empty", mkv.exists() && mkv.length() > 512L)

            // 4. VP9 + Opus -> WebM
            val webm = File(dir, "sample_vp9.webm")
            runFf("VP9/Opus WebM", "-i", mp4.absolutePath, "-c:v", "libvpx-vp9", "-crf", "32", "-b:v", "0", "-c:a", "libopus", "-b:a", "96k", webm.absolutePath)
            assertTrue("WebM output must be non-empty", webm.exists() && webm.length() > 512L)

            // 5. Audio extractions: MP3, OGG Vorbis, FLAC, WAV
            val mp3 = File(dir, "a.mp3")
            runFf("MP3", "-i", mp4.absolutePath, "-vn", "-c:a", "libmp3lame", "-b:a", "192k", mp3.absolutePath)
            assertTrue(mp3.exists() && mp3.length() > 512L)

            val ogg = File(dir, "a.ogg")
            runFf("OGG Vorbis", "-i", mp4.absolutePath, "-vn", "-c:a", "libvorbis", "-b:a", "128k", ogg.absolutePath)
            assertTrue(ogg.exists() && ogg.length() > 512L)

            val flac = File(dir, "a.flac")
            runFf("FLAC", "-i", mp4.absolutePath, "-vn", "-c:a", "flac", flac.absolutePath)
            assertTrue(flac.exists() && flac.length() > 256L)

            val wav = File(dir, "a.wav")
            runFf("WAV", "-i", mp4.absolutePath, "-vn", "-c:a", "pcm_s16le", wav.absolutePath)
            assertTrue(wav.exists() && wav.length() > 1024L)

            // 6. Video -> GIF with palettegen + paletteuse + lanczos
            val gif = File(dir, "anim.gif")
            runFf(
                "GIF Palette",
                "-i", mp4.absolutePath,
                "-vf", "fps=10,scale=160:-1:flags=lanczos,split[s0][s1];[s0]palettegen[p];[s1][p]paletteuse",
                "-loop", "0", gif.absolutePath
            )
            assertTrue(gif.exists() && gif.length() > 512L)

            // 7. Thumbnail extraction via VideoThumbnailEngine (image2pipe + mjpeg + scale)
            val thumb = VideoThumbnailEngine.extractViaFfmpeg(mp4, maxDim = 180, customFfmpegPath = ffmpeg)
            assertNotNull("Minimal FFmpeg must extract MJPEG thumbnail cleanly", thumb)
            assertTrue(thumb!!.width in 1..180 && thumb.height in 1..180)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun apkAndExeAndOfficeContainersAreNotClassifiedAsArchives() {
        val dir = java.nio.file.Files.createTempDirectory("angitq_non_archive_ext_test").toFile()
        try {
            fun writeZipBytes(name: String): File {
                val f = File(dir, name)
                java.util.zip.ZipOutputStream(f.outputStream()).use { zos ->
                    zos.putNextEntry(java.util.zip.ZipEntry("dummy.txt"))
                    zos.write("hello".toByteArray())
                    zos.closeEntry()
                }
                return f
            }

            val apk = writeZipBytes("sample_app.apk")
            val xapk = writeZipBytes("sample_bundle.xapk")
            val apks = writeZipBytes("sample_splits.apks")
            val apkm = writeZipBytes("sample_mirror.apkm")
            val exe = writeZipBytes("installer_sfx.exe")
            val docx = writeZipBytes("report.docx")
            val realZip = writeZipBytes("real_archive.zip")

            assertFalse("APK must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(apk))
            assertFalse("XAPK must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(xapk))
            assertFalse("APKS must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(apks))
            assertFalse("APKM must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(apkm))
            assertFalse("EXE must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(exe))
            assertFalse("DOCX must not be classified as archive", ArchiveEngine.isArchiveOrSplitFile(docx))
            assertTrue("Real ZIP must still be classified as archive", ArchiveEngine.isArchiveOrSplitFile(realZip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun extractApkIconBytesPrefersHighDensityLauncherIcon() {
        val dir = java.nio.file.Files.createTempDirectory("angitq_apk_icon_test").toFile()
        try {
            val mdpiPayload = ByteArray(120) { 0x11 }
            val xxhdpiPayload = ByteArray(180) { 0x22 }
            val apk = File(dir, "demo.apk")
            java.util.zip.ZipOutputStream(apk.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("res/mipmap-mdpi-v4/ic_launcher.png"))
                zos.write(mdpiPayload)
                zos.closeEntry()
                zos.putNextEntry(java.util.zip.ZipEntry("res/mipmap-xxhdpi-v4/ic_launcher.webp"))
                zos.write(xxhdpiPayload)
                zos.closeEntry()
            }

            val extracted = ApkAnalyzerEngine.extractApkIconBytes(apk)
            assertNotNull("Expected extracted APK icon bytes", extracted)
            assertTrue("Expected xxhdpi icon to win over mdpi", extracted!!.contentEquals(xxhdpiPayload))

            val xapkPayload = ByteArray(140) { 0x33 }
            val xapk = File(dir, "demo.xapk")
            java.util.zip.ZipOutputStream(xapk.outputStream()).use { zos ->
                zos.putNextEntry(java.util.zip.ZipEntry("icon.png"))
                zos.write(xapkPayload)
                zos.closeEntry()
            }
            val extractedXapk = ApkAnalyzerEngine.extractApkIconBytes(xapk)
            assertNotNull("Expected extracted XAPK icon bytes", extractedXapk)
            assertTrue(extractedXapk!!.contentEquals(xapkPayload))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bidirectionalOfficeAndArchiveDisguiseDetection_worksAccurately() {
        val dir = tempFolder.newFolder("office_archive_bidir")

        fun writeZipEntries(name: String, entries: Map<String, ByteArray>): File {
            val f = File(dir, name)
            ZipOutputStream(f.outputStream()).use { zos ->
                entries.forEach { (entryName, data) ->
                    zos.putNextEntry(ZipEntry(entryName))
                    zos.write(data)
                    zos.closeEntry()
                }
            }
            return f
        }

        fun writeMinimalOle2(name: String, streamNames: List<String>): File {
            // Minimal valid 1024-byte CFBF file: 512-byte header + 512-byte directory sector (sector 0)
            val buf = ByteArray(1024)
            val sig = byteArrayOf(
                0xD0.toByte(), 0xCF.toByte(), 0x11.toByte(), 0xE0.toByte(),
                0xA1.toByte(), 0xB1.toByte(), 0x1A.toByte(), 0xE1.toByte()
            )
            System.arraycopy(sig, 0, buf, 0, 8)
            // Byte order 0xFFFE at offset 28, sectorShift = 9 (512B) at offset 30
            buf[28] = 0xFE.toByte(); buf[29] = 0xFF.toByte()
            buf[30] = 9; buf[31] = 0
            // First directory sector = 0 at offset 48 (already 0), DIFAT[0..108] = FREESECT (0xFFFFFFFF)
            for (i in 0 until 109) {
                val off = 76 + i * 4
                buf[off] = 0xFF.toByte(); buf[off + 1] = 0xFF.toByte()
                buf[off + 2] = 0xFF.toByte(); buf[off + 3] = 0xFF.toByte()
            }
            val allNames = listOf("Root Entry") + streamNames
            allNames.take(4).forEachIndexed { idx, entryName ->
                val base = 512 + idx * 128
                val utf16 = (entryName + "\u0000").toByteArray(Charsets.UTF_16LE)
                System.arraycopy(utf16, 0, buf, base, minOf(utf16.size, 64))
                val nameLen = minOf(utf16.size, 64)
                buf[base + 64] = (nameLen and 0xFF).toByte()
                buf[base + 65] = ((nameLen ushr 8) and 0xFF).toByte()
                buf[base + 66] = if (idx == 0) 5.toByte() else 2.toByte() // Root or Stream
            }
            return File(dir, name).also { it.writeBytes(buf) }
        }

        // 1. Genuine Office documents (must NEVER be flagged as disguised archives)
        val realDocx = writeZipEntries(
            "contract.docx",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "_rels/.rels" to "<Relationships/>".toByteArray(),
                "word/document.xml" to "<w:document/>".toByteArray()
            )
        )
        val realXlsx = writeZipEntries(
            "ledger.xlsx",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "xl/workbook.xml" to "<workbook/>".toByteArray()
            )
        )
        val realPptx = writeZipEntries(
            "deck.pptx",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "ppt/presentation.xml" to "<presentation/>".toByteArray()
            )
        )
        val realOleDoc = writeMinimalOle2("legacy.doc", listOf("WordDocument"))
        assertNull(FileDetector.detectDisguisedArchiveInOfficeFile(realDocx))
        assertNull(FileDetector.detectDisguisedArchiveInOfficeFile(realXlsx))
        assertNull(FileDetector.detectDisguisedArchiveInOfficeFile(realPptx))
        assertNull(FileDetector.detectDisguisedArchiveInOfficeFile(realOleDoc))
        assertFalse(ArchiveEngine.isArchiveOrSplitFile(realDocx))
        assertFalse(ArchiveEngine.isArchiveOrSplitFile(realOleDoc))

        // 2. Direction 1: Archives renamed to Office extensions
        val zipAsDocx = writeZipEntries("backup.docx", mapOf("readme.txt" to "hello".toByteArray()))
        val zipAsDoubleDocx = writeZipEntries("photos.zip.docx", mapOf("a.txt" to "123".toByteArray()))
        val sevenZAsXlsx = File(dir, "pack.xlsx").apply {
            writeBytes(byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0x00, 0x04, 0, 0, 0, 0))
        }
        val rarAsPptx = File(dir, "data.pptx").apply {
            writeBytes(byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1A, 0x07, 0x01, 0x00, 0, 0, 0, 0))
        }
        assertEquals("zip", FileDetector.detectDisguisedArchiveInOfficeFile(zipAsDocx))
        assertEquals("zip", FileDetector.detectDisguisedArchiveInOfficeFile(zipAsDoubleDocx))
        assertEquals("7z", FileDetector.detectDisguisedArchiveInOfficeFile(sevenZAsXlsx))
        assertEquals("rar", FileDetector.detectDisguisedArchiveInOfficeFile(rarAsPptx))

        // 3. Direction 2: Office documents renamed to Archive extensions (and fake split volume)
        val docxAsZip = writeZipEntries(
            "report.zip",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "word/document.xml" to "<w:document/>".toByteArray()
            )
        )
        val docxAsDoubleZip = writeZipEntries(
            "summary.docx.zip",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "word/document.xml" to "<w:document/>".toByteArray()
            )
        )
        val docxAsFakeSplit = writeZipEntries(
            "manual.7z.001",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "word/document.xml" to "<w:document/>".toByteArray()
            )
        )
        val xlsxAs7z = writeZipEntries(
            "budget.7z",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "xl/workbook.xml" to "<workbook/>".toByteArray()
            )
        )
        val pptxAsRar = writeZipEntries(
            "slides.rar",
            mapOf(
                "[Content_Types].xml" to "<Types/>".toByteArray(),
                "ppt/presentation.xml" to "<presentation/>".toByteArray()
            )
        )
        val odtAsZip = writeZipEntries(
            "memo.zip",
            mapOf(
                "mimetype" to "application/vnd.oasis.opendocument.text".toByteArray(),
                "content.xml" to "<office:document-content/>".toByteArray()
            )
        )
        val oleDocAsZip = writeMinimalOle2("old_letter.zip", listOf("WordDocument"))
        val oleXlsAs7z = writeMinimalOle2("old_sheet.7z", listOf("Workbook"))
        val olePptAsRar = writeMinimalOle2("old_deck.rar", listOf("PowerPoint Document"))
        val encOoxmlAsZip = writeMinimalOle2("secret.xlsx.zip", listOf("EncryptionInfo", "EncryptedPackage"))
        val rtfAsZip = File(dir, "note.zip").apply { writeText("{\\rtf1\\ansi Hello Office}") }

        // Negative controls: OLE2 MSI installer & normal plain ZIP must NOT be detected as Office
        val msiInstaller = writeMinimalOle2("setup.msi", listOf("_SummaryInformation", "Property"))
        val plainZip = writeZipEntries("normal.zip", mapOf("hello.txt" to "world".toByteArray()))

        assertEquals("docx", FileDetector.detectRealOfficeDocumentExtension(docxAsZip))
        assertEquals("docx", FileDetector.detectRealOfficeDocumentExtension(docxAsDoubleZip))
        assertEquals("docx", FileDetector.detectRealOfficeDocumentExtension(docxAsFakeSplit))
        assertEquals("xlsx", FileDetector.detectRealOfficeDocumentExtension(xlsxAs7z))
        assertEquals("pptx", FileDetector.detectRealOfficeDocumentExtension(pptxAsRar))
        assertEquals("odt", FileDetector.detectRealOfficeDocumentExtension(odtAsZip))
        assertEquals("doc", FileDetector.detectRealOfficeDocumentExtension(oleDocAsZip))
        assertEquals("xls", FileDetector.detectRealOfficeDocumentExtension(oleXlsAs7z))
        assertEquals("ppt", FileDetector.detectRealOfficeDocumentExtension(olePptAsRar))
        assertEquals("xlsx", FileDetector.detectRealOfficeDocumentExtension(encOoxmlAsZip))
        assertEquals("rtf", FileDetector.detectRealOfficeDocumentExtension(rtfAsZip))
        assertNull("OLE2 MSI must not be misidentified as Office", FileDetector.detectRealOfficeDocumentExtension(msiInstaller))
        assertNull("Plain ZIP must not be misidentified as Office", FileDetector.detectRealOfficeDocumentExtension(plainZip))

        // 4. End-to-end batch suffix resolution in MagicFixTab engine
        val allTestFiles = listOf(
            realDocx, realXlsx, realPptx, realOleDoc,
            zipAsDocx, zipAsDoubleDocx, sevenZAsXlsx, rarAsPptx,
            docxAsZip, docxAsDoubleZip, docxAsFakeSplit, xlsxAs7z, pptxAsRar, odtAsZip,
            oleDocAsZip, oleXlsAs7z, olePptAsRar, encOoxmlAsZip, rtfAsZip,
            msiInstaller, plainZip
        )
        val fixes = FileDetector.resolveBatchCorrectedFileNames(allTestFiles)
        assertNull(fixes[realDocx.absolutePath])
        assertNull(fixes[realXlsx.absolutePath])
        assertNull(fixes[realPptx.absolutePath])
        assertNull(fixes[realOleDoc.absolutePath])
        assertNull(fixes[plainZip.absolutePath])
        assertNull(fixes[msiInstaller.absolutePath])

        assertEquals("backup.zip", fixes[zipAsDocx.absolutePath])
        assertEquals("photos.zip", fixes[zipAsDoubleDocx.absolutePath])
        assertEquals("pack.7z", fixes[sevenZAsXlsx.absolutePath])
        assertEquals("data.rar", fixes[rarAsPptx.absolutePath])

        assertEquals("report.docx", fixes[docxAsZip.absolutePath])
        assertEquals("summary.docx", fixes[docxAsDoubleZip.absolutePath])
        assertEquals("manual.docx", fixes[docxAsFakeSplit.absolutePath])
        assertEquals("budget.xlsx", fixes[xlsxAs7z.absolutePath])
        assertEquals("slides.pptx", fixes[pptxAsRar.absolutePath])
        assertEquals("memo.odt", fixes[odtAsZip.absolutePath])
        assertEquals("old_letter.doc", fixes[oleDocAsZip.absolutePath])
        assertEquals("old_sheet.xls", fixes[oleXlsAs7z.absolutePath])
        assertEquals("old_deck.ppt", fixes[olePptAsRar.absolutePath])
        assertEquals("secret.xlsx", fixes[encOoxmlAsZip.absolutePath])
        assertEquals("note.rtf", fixes[rtfAsZip.absolutePath])
    }

    @Test
    fun testRawByteSliceZipDetectionAndPasswordErrorHelpers() {
        val dir = java.nio.file.Files.createTempDirectory("angitq-mv-stream-test-").toFile()
        try {
            val raw1 = File(dir, "huge.zip.001").apply {
                writeBytes(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x00, 0x00))
            }
            val raw2 = File(dir, "huge.zip.002").apply {
                writeBytes(byteArrayOf(0x01, 0x02, 0x03, 0x04))
            }
            assertTrue(ArchiveEngine.isRawByteSliceZip(listOf(raw1, raw2)))
            assertFalse(ArchiveEngine.isRawByteSliceZip(listOf(raw1)))

            val pk1 = File(dir, "classic.z01").apply {
                writeBytes(byteArrayOf(0x50, 0x4B, 0x07, 0x08, 0x50, 0x4B, 0x03, 0x04))
            }
            val pk2 = File(dir, "classic.zip").apply {
                writeBytes(byteArrayOf(0x50, 0x4B, 0x05, 0x06))
            }
            assertFalse(ArchiveEngine.isRawByteSliceZip(listOf(pk1, pk2)))

            assertTrue(ArchiveEngine.isPasswordRelatedError(IllegalStateException("密码错误")))
            assertTrue(ArchiveEngine.isPasswordRelatedError(IllegalStateException("需要密码")))
            assertFalse(ArchiveEngine.isPasswordRelatedError(IllegalStateException("磁盘空间不足")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
