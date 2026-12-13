package com.angitq.toolbox.core

import com.angitq.toolbox.core.archive.ArchiveEngine
import com.angitq.toolbox.core.archive.FileDetector
import com.angitq.toolbox.core.tools.BiliCacheKind
import com.angitq.toolbox.core.tools.BiliMergeEngine
import com.angitq.toolbox.core.tools.CamouflageProbe
import com.angitq.toolbox.core.tools.ConfusionAlgorithm
import com.angitq.toolbox.core.tools.FileCamouflageEngine
import com.angitq.toolbox.core.tools.ImageConfusionEngine
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import java.util.Random

class CoreEnginesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun pkwareModifiedSuffixSplitZip_zeroRenameExtract_and_batchCorrect() {
        val srcDir = tempFolder.newFolder("src")
        val payload = File(srcDir, "large_data.bin")
        // Create ~220 KB of semi-random data so Zip4j creates >= 3 split volumes (64KB each)
        val rng = Random(42L)
        val bytes = ByteArray(220 * 1024).also { rng.nextBytes(it) }
        payload.writeBytes(bytes)

        val splitDir = tempFolder.newFolder("split")
        val zipTarget = File(splitDir, "123.zip")
        ArchiveEngine.compressArchive(
            sourceFiles = listOf(payload),
            destFile = zipTarget,
            format = "zip",
            volumeSizeBytes = 70 * 1024L
        )

        val z01 = File(splitDir, "123.z01")
        val z02 = File(splitDir, "123.z02")
        assertTrue("Expected 123.z01", z01.exists())
        assertTrue("Expected 123.z02", z02.exists())
        assertTrue("Expected 123.zip", zipTarget.exists())

        // Corrupt the first volume's extension: 123.z01 -> 123.z01zx
        val modifiedZ01 = File(splitDir, "123.z01zx")
        assertTrue(z01.renameTo(modifiedZ01))

        // 1. Verify batch smart correction restores 123.z01zx -> 123.z01
        val plan = ArchiveEngine.planBatchCorrection(listOf(modifiedZ01, z02, zipTarget))
        assertEquals(1, plan.size)
        assertEquals("123.z01", plan.first().targetName)

        // 2. Verify zero-rename extraction succeeds directly from 123.z01zx OR 123.zip without renaming!
        val outDir = tempFolder.newFolder("out")
        ArchiveEngine.extractArchive(modifiedZ01, outDir)
        val extracted = File(outDir, "large_data.bin")
        assertTrue("Expected extracted large_data.bin", extracted.exists())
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
    fun fileCamouflage_polyglotZip_and_mencEncryptedPng_roundTrip() {
        val work = tempFolder.newFolder("camo")
        val coverPng = File(work, "cover.png")
        // Minimal valid 1x1 PNG
        val img = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
        javax.imageio.ImageIO.write(img, "png", coverPng)

        val secretFile = File(work, "secret_note.txt")
        secretFile.writeText("Hello AngiTQ Windows Desktop 2026!", Charsets.UTF_8)

        // 1. Polyglot PNG + AES-encrypted ZIP
        val disguised = File(work, "disguised_cover.png")
        FileCamouflageEngine.createPolyglotDisguise(
            coverFile = coverPng,
            payloadFiles = listOf(secretFile),
            outputFile = disguised,
            password = "pass123"
        )
        val probe1 = FileCamouflageEngine.probeFile(disguised)
        assertTrue("Expected EmbeddedArchive(zip), got $probe1", probe1 is CamouflageProbe.EmbeddedArchive && probe1.format == "zip")

        val out1 = tempFolder.newFolder("camo_out1")
        FileCamouflageEngine.restoreDisguisedFile(disguised, out1, password = "pass123")
        assertEquals("Hello AngiTQ Windows Desktop 2026!", File(out1, "secret_note.txt").readText(Charsets.UTF_8))

        // 2. _ANGITQ_MENC_ AES-256-CBC encrypted PNG
        val mencPng = File(work, "encrypted_video.png")
        FileCamouflageEngine.createEncryptedPngDisguise(secretFile, "mySecretPwd", mencPng)
        assertTrue(FileDetector.isEncryptedVideoPng(mencPng))
        assertEquals(CamouflageProbe.EncryptedVideoPng, FileCamouflageEngine.probeFile(mencPng))

        val out2 = tempFolder.newFolder("camo_out2")
        FileCamouflageEngine.restoreDisguisedFile(mencPng, out2, password = "mySecretPwd")
        assertEquals("Hello AngiTQ Windows Desktop 2026!", File(out2, "secret_note.txt").readText(Charsets.UTF_8))
    }

    @Test
    fun biliMergeEngine_scansAndroidAndPcCaches_and_strips9ByteZeroHeader() {
        val root = tempFolder.newFolder("bili_root")

        // 1. Mock Android cache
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

        // 2. Mock PC Windows Bilibili cache with 9-byte '000000000' obfuscation prefix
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

        // Verify 9-byte '000000000' obfuscation stripping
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
}
