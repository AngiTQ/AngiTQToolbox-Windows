package com.angitq.toolbox.core.tools

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

data class ApkCertInfo(
    val subjectDn: String,
    val issuerDn: String,
    val sha256: String,
    val sha1: String,
    val validFrom: String,
    val validUntil: String,
    val sigAlgName: String
)

data class ApkAnalysisResult(
    val sourceFile: File,
    val bundleType: String,
    val fileSize: Long,
    val fileSha256: String,
    val packageName: String,
    val appLabel: String,
    val versionName: String,
    val versionCode: String,
    val minSdk: String,
    val targetSdk: String,
    val permissions: List<String>,
    val activitiesCount: Int,
    val servicesCount: Int,
    val receiversCount: Int,
    val providersCount: Int,
    val abis: List<String>,
    val dexCount: Int,
    val splitEntries: List<String>,
    val hasV2OrV3SignatureBlock: Boolean,
    val certificates: List<ApkCertInfo>,
    val iconBytes: ByteArray?
)

object ApkAnalyzerEngine {

    private val PERMISSION_HINTS = mapOf(
        "android.permission.INTERNET" to "网络访问",
        "android.permission.CAMERA" to "相机拍照/录像",
        "android.permission.RECORD_AUDIO" to "麦克风录音",
        "android.permission.ACCESS_FINE_LOCATION" to "精确定位 (GPS)",
        "android.permission.ACCESS_COARSE_LOCATION" to "粗略定位",
        "android.permission.READ_EXTERNAL_STORAGE" to "读取外部存储",
        "android.permission.WRITE_EXTERNAL_STORAGE" to "写入外部存储",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "所有文件管理权限",
        "android.permission.REQUEST_INSTALL_PACKAGES" to "请求安装应用包",
        "android.permission.QUERY_ALL_PACKAGES" to "读取已安装应用列表",
        "android.permission.READ_CONTACTS" to "读取通讯录",
        "android.permission.READ_PHONE_STATE" to "读取设备状态",
        "android.permission.POST_NOTIFICATIONS" to "发送通知",
        "android.permission.SYSTEM_ALERT_WINDOW" to "悬浮窗显示",
        "android.permission.FOREGROUND_SERVICE" to "前台服务"
    )

    fun permissionLabel(perm: String): String = PERMISSION_HINTS[perm] ?: ""

    fun analyze(file: File): ApkAnalysisResult {
        require(file.exists() && file.isFile) { "文件不存在: ${file.absolutePath}" }
        val ext = file.extension.lowercase(Locale.ROOT)
        val sha256 = computeSha256(file)

        if (ext == "apks" || ext == "xapk" || ext == "apkm") {
            return analyzeSplitBundle(file, ext.uppercase(Locale.ROOT), sha256)
        }
        return analyzeSingleApk(file, file, "APK", sha256, emptyList())
    }

    private fun isRasterIconPath(path: String): Boolean {
        val lower = path.lowercase(Locale.ROOT)
        return lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
    }

    private fun isApkIconEntryName(name: String): Boolean {
        val lower = name.lowercase(Locale.ROOT)
        if (!lower.startsWith("res/") || !isRasterIconPath(lower)) return false
        if (lower.endsWith(".9.png")) return false
        val base = lower.substringAfterLast('/')
        return base.contains("ic_launcher") ||
            base.contains("app_icon") ||
            base.contains("app_avatar") ||
            base.contains("icon_launcher") ||
            base == "icon.png" ||
            base == "icon.webp"
    }

    private fun scoreApkIconEntry(name: String, size: Long): Int {
        val lower = name.lowercase(Locale.ROOT)
        val base = lower.substringAfterLast('/')
        var score = when {
            lower.contains("xxxhdpi") -> 500_000
            lower.contains("xxhdpi") -> 400_000
            lower.contains("xhdpi") -> 300_000
            lower.contains("hdpi") -> 200_000
            lower.contains("anydpi") -> 150_000
            else -> 100_000
        }
        when {
            base.startsWith("ic_launcher_round.") -> score += 80_000
            base.startsWith("ic_launcher.") -> score += 75_000
            base.contains("background") || base.contains("monochrome") -> score -= 250_000
            base.contains("foreground") -> score -= 80_000
        }
        if (lower.endsWith(".png")) score += 5_000
        return score + size.toInt().coerceIn(0, 99_999)
    }

    /**
     * Lightweight, fast icon extraction for .apk / .xapk / .apks / .apkm files used by file browser
     * grid & list thumbnails. Skips SHA-256 hashing and certificate parsing completely.
     */
    fun extractApkIconBytes(file: File): ByteArray? {
        if (!file.exists() || !file.isFile) return null
        val ext = file.extension.lowercase(Locale.ROOT)
        return runCatching {
            ZipFile(file).use { zf ->
                val entries = zf.entries().toList()
                if (ext != "apk") {
                    val topIcon = entries.firstOrNull { e ->
                        !e.isDirectory && (
                            e.name.equals("icon.png", true) ||
                            e.name.equals("icon.webp", true) ||
                            e.name.equals("icon.jpg", true)
                        )
                    }
                    if (topIcon != null) {
                        val bytes = zf.getInputStream(topIcon).use { it.readBytes() }
                        if (bytes.size > 64) return@runCatching bytes
                    }
                    val baseApkEntry = entries.firstOrNull {
                        !it.isDirectory && File(it.name).name.lowercase(Locale.ROOT) in setOf("base.apk", "base-master.apk")
                    } ?: entries.filter { !it.isDirectory && it.name.endsWith(".apk", true) }
                        .maxByOrNull { it.size }
                    if (baseApkEntry != null) {
                        return@runCatching extractIconFromNestedApkStream(zf, baseApkEntry)
                    }
                }
                extractIconFromOpenApkZip(zf, entries)
            }
        }.getOrNull()
    }

    private fun extractIconFromOpenApkZip(zf: ZipFile, entries: List<ZipEntry>): ByteArray? {
        var iconPathHint = ""
        val manifestEntry = zf.getEntry("AndroidManifest.xml")
        if (manifestEntry != null) {
            runCatching {
                val manifestBytes = zf.getInputStream(manifestEntry).use { it.readBytes() }
                iconPathHint = parseBinaryAxml(manifestBytes).iconString
            }
        }
        val candidates = buildList {
            if (isRasterIconPath(iconPathHint)) {
                zf.getEntry(iconPathHint)?.let { add(it) }
            }
            entries.filter { e -> !e.isDirectory && isApkIconEntryName(e.name) }
                .sortedByDescending { e -> scoreApkIconEntry(e.name, e.size) }
                .forEach { add(it) }
        }
        for (cand in candidates) {
            val bytes = runCatching { zf.getInputStream(cand).use { it.readBytes() } }.getOrNull()
            if (bytes != null && bytes.size > 64) return bytes
        }
        return null
    }

    private fun extractIconFromNestedApkStream(outerZip: ZipFile, innerApkEntry: ZipEntry): ByteArray? {
        var bestBytes: ByteArray? = null
        var bestScore = Int.MIN_VALUE
        outerZip.getInputStream(innerApkEntry).use { raw ->
            ZipInputStream(raw.buffered()).use { zis ->
                while (true) {
                    val e = zis.nextEntry ?: break
                    if (!e.isDirectory && isApkIconEntryName(e.name)) {
                        val score = scoreApkIconEntry(e.name, e.size.coerceAtLeast(0L))
                        if (score > bestScore) {
                            val bytes = zis.readBytes()
                            if (bytes.size > 64) {
                                bestScore = score
                                bestBytes = bytes
                            }
                        }
                    }
                    zis.closeEntry()
                }
            }
        }
        return bestBytes
    }

    private fun analyzeSplitBundle(bundleFile: File, bundleType: String, sha256: String): ApkAnalysisResult {
        val splits = mutableListOf<String>()
        var tempBase: File? = null
        var xapkIcon: ByteArray? = null
        try {
            ZipFile(bundleFile).use { zf ->
                val entries = zf.entries().toList()
                val apkEntries = entries.filter { !it.isDirectory && it.name.lowercase(Locale.ROOT).endsWith(".apk") }
                splits.addAll(apkEntries.map { "${it.name} (${it.size / 1024} KB)" })

                val iconEntry = entries.firstOrNull { it.name.equals("icon.png", ignoreCase = true) }
                if (iconEntry != null) {
                    xapkIcon = zf.getInputStream(iconEntry).use { it.readBytes() }
                }

                val baseEntry = apkEntries.firstOrNull {
                    val n = File(it.name).name.lowercase(Locale.ROOT)
                    n == "base.apk" || n == "base-master.apk"
                } ?: apkEntries.maxByOrNull { it.size }
                    ?: throw IllegalStateException("未在 $bundleType 中找到内置 APK 文件")

                tempBase = File.createTempFile("angitq_base_", ".apk")
                zf.getInputStream(baseEntry).use { ins ->
                    tempBase!!.outputStream().use { out -> ins.copyTo(out) }
                }
            }
            val baseResult = analyzeSingleApk(tempBase!!, bundleFile, bundleType, sha256, splits)
            return if (baseResult.iconBytes == null && xapkIcon != null) {
                baseResult.copy(iconBytes = xapkIcon)
            } else baseResult
        } finally {
            tempBase?.delete()
        }
    }

    private fun analyzeSingleApk(
        apkFile: File,
        displaySource: File,
        bundleType: String,
        fileSha256: String,
        splitEntries: List<String>
    ): ApkAnalysisResult {
        var packageName = ""
        var versionName = ""
        var versionCode = ""
        var minSdk = ""
        var targetSdk = ""
        var appLabelRaw = ""
        var appLabelResId = 0
        var iconPathHint = ""
        val permissions = linkedSetOf<String>()
        var activities = 0
        var services = 0
        var receivers = 0
        var providers = 0
        val abis = linkedSetOf<String>()
        var dexCount = 0
        val certs = mutableListOf<ApkCertInfo>()
        var iconBytes: ByteArray? = null

        ZipFile(apkFile).use { zf ->
            val entries = zf.entries().toList()
            for (e in entries) {
                val n = e.name
                if (n.startsWith("lib/") && n.endsWith(".so")) {
                    val parts = n.split('/')
                    if (parts.size >= 3) abis.add(parts[1])
                }
                if (n.matches(Regex("^classes\\d*\\.dex$"))) {
                    dexCount++
                }
                if (n.startsWith("META-INF/") && (n.endsWith(".RSA", true) || n.endsWith(".DSA", true) || n.endsWith(".EC", true))) {
                    runCatching {
                        val bytes = zf.getInputStream(e).use { it.readBytes() }
                        certs.addAll(parsePkcs7Certificates(bytes))
                    }
                }
            }

            val manifestEntry = zf.getEntry("AndroidManifest.xml")
            if (manifestEntry != null) {
                val axmlBytes = zf.getInputStream(manifestEntry).use { it.readBytes() }
                val parsed = parseBinaryAxml(axmlBytes)
                packageName = parsed.packageName
                versionName = parsed.versionName
                versionCode = parsed.versionCode
                minSdk = parsed.minSdk
                targetSdk = parsed.targetSdk
                appLabelRaw = parsed.appLabel
                appLabelResId = parsed.appLabelResId
                iconPathHint = parsed.iconString
                permissions.addAll(parsed.permissions)
                activities = parsed.activities
                services = parsed.services
                receivers = parsed.receivers
                providers = parsed.providers
            }

            if (appLabelRaw.isBlank() && appLabelResId != 0) {
                val arscEntry = zf.getEntry("resources.arsc")
                if (arscEntry != null) {
                    val arscBytes = zf.getInputStream(arscEntry).use { it.readBytes() }
                    appLabelRaw = resolveStringFromArsc(arscBytes, appLabelResId) ?: ""
                }
            }

            val iconCandidates = buildList {
                if (isRasterIconPath(iconPathHint)) {
                    zf.getEntry(iconPathHint)?.let { add(it) }
                }
                entries.filter { e -> !e.isDirectory && isApkIconEntryName(e.name) }
                    .sortedByDescending { e -> scoreApkIconEntry(e.name, e.size) }
                    .forEach { add(it) }
            }
            for (cand in iconCandidates) {
                val bytes = runCatching { zf.getInputStream(cand).use { it.readBytes() } }.getOrNull()
                if (bytes != null && bytes.size > 64) {
                    iconBytes = bytes
                    break
                }
            }
        }

        val hasV2Block = detectApkSigBlockV2(apkFile)

        return ApkAnalysisResult(
            sourceFile = displaySource,
            bundleType = bundleType,
            fileSize = displaySource.length(),
            fileSha256 = fileSha256,
            packageName = packageName.ifBlank { "(未解析)" },
            appLabel = appLabelRaw.ifBlank { displaySource.nameWithoutExtension },
            versionName = versionName.ifBlank { "-" },
            versionCode = versionCode.ifBlank { "-" },
            minSdk = minSdk.ifBlank { "-" },
            targetSdk = targetSdk.ifBlank { "-" },
            permissions = permissions.sorted(),
            activitiesCount = activities,
            servicesCount = services,
            receiversCount = receivers,
            providersCount = providers,
            abis = abis.sorted(),
            dexCount = dexCount,
            splitEntries = splitEntries,
            hasV2OrV3SignatureBlock = hasV2Block,
            certificates = certs,
            iconBytes = iconBytes
        )
    }

    private fun detectApkSigBlockV2(apkFile: File): Boolean {
        return runCatching {
            val magic = "APK Sig Block 42".toByteArray(Charsets.US_ASCII)
            RandomAccessFile(apkFile, "r").use { raf ->
                val len = raf.length()
                if (len < 64L) return false
                val readLen = minOf(len, 65557L).toInt()
                val tail = ByteArray(readLen)
                raf.seek(len - readLen)
                raf.readFully(tail)
                var cdOffset = -1L
                for (i in readLen - 22 downTo 0) {
                    if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                        tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                    ) {
                        val bb = ByteBuffer.wrap(tail, i + 16, 4).order(ByteOrder.LITTLE_ENDIAN)
                        cdOffset = bb.int.toLong() and 0xFFFFFFFFL
                        break
                    }
                }
                if (cdOffset < 24L || cdOffset > len) return false
                val probe = ByteArray(16)
                raf.seek(cdOffset - 16L)
                raf.readFully(probe)
                probe.contentEquals(magic)
            }
        }.getOrDefault(false)
    }

    private fun parsePkcs7Certificates(bytes: ByteArray): List<ApkCertInfo> {
        val cf = CertificateFactory.getInstance("X.509")
        val dateFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val parsed = cf.generateCertificates(ByteArrayInputStream(bytes))
        return parsed.mapNotNull { c ->
            val x = c as? X509Certificate ?: return@mapNotNull null
            val enc = x.encoded
            ApkCertInfo(
                subjectDn = x.subjectX500Principal.name,
                issuerDn = x.issuerX500Principal.name,
                sha256 = digestHex("SHA-256", enc),
                sha1 = digestHex("SHA-1", enc),
                validFrom = dateFmt.format(x.notBefore),
                validUntil = dateFmt.format(x.notAfter),
                sigAlgName = x.sigAlgName
            )
        }
    }

    private data class ParsedAxml(
        val packageName: String = "",
        val versionName: String = "",
        val versionCode: String = "",
        val minSdk: String = "",
        val targetSdk: String = "",
        val appLabel: String = "",
        val appLabelResId: Int = 0,
        val iconString: String = "",
        val permissions: List<String> = emptyList(),
        val activities: Int = 0,
        val services: Int = 0,
        val receivers: Int = 0,
        val providers: Int = 0
    )

    private fun parseBinaryAxml(data: ByteArray): ParsedAxml {
        if (data.size < 8) return ParsedAxml()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.short.toInt() and 0xFFFF
        if (rootType != 0x0003) return ParsedAxml()
        buf.short
        val totalSize = buf.int

        var strings: List<String> = emptyList()
        var pkg = ""
        var verName = ""
        var verCode = ""
        var minSdk = ""
        var targetSdk = ""
        var appLabel = ""
        var appLabelResId = 0
        var iconStr = ""
        val perms = mutableListOf<String>()
        var act = 0
        var srv = 0
        var rcv = 0
        var prv = 0

        var pos = 8
        while (pos + 8 <= minOf(data.size, totalSize)) {
            val chunkType = readU16(data, pos)
            val headerSize = readU16(data, pos + 2)
            val chunkSize = readI32(data, pos + 4)
            if (chunkSize < 8 || pos + chunkSize > data.size) break

            when (chunkType) {
                0x0001 -> {
                    strings = parseStringPool(data, pos, chunkSize)
                }
                0x0102 -> {
                    if (pos + 36 <= data.size) {
                        val nameIdx = readI32(data, pos + 20)
                        val attrStart = readU16(data, pos + 24)
                        val attrSize = readU16(data, pos + 26)
                        val attrCount = readU16(data, pos + 28)
                        val tagName = strings.getOrNull(nameIdx).orEmpty()

                        when (tagName) {
                            "activity", "activity-alias" -> act++
                            "service" -> srv++
                            "receiver" -> rcv++
                            "provider" -> prv++
                        }

                        var attrPos = pos + headerSize + attrStart
                        for (i in 0 until attrCount) {
                            if (attrPos + 20 > pos + chunkSize) break
                            val aNameIdx = readI32(data, attrPos + 4)
                            val aRawValIdx = readI32(data, attrPos + 8)
                            val aDataType = data[attrPos + 15].toInt() and 0xFF
                            val aData = readI32(data, attrPos + 16)
                            val aName = strings.getOrNull(aNameIdx).orEmpty()
                            val strVal = when {
                                aDataType == 0x03 -> strings.getOrNull(aData).orEmpty()
                                aRawValIdx >= 0 -> strings.getOrNull(aRawValIdx).orEmpty()
                                aDataType in 0x10..0x12 -> aData.toString()
                                else -> ""
                            }

                            when (tagName) {
                                "manifest" -> when (aName) {
                                    "package" -> pkg = strVal
                                    "versionName" -> verName = strVal
                                    "versionCode" -> verCode = aData.toString()
                                }
                                "uses-sdk" -> when (aName) {
                                    "minSdkVersion" -> minSdk = aData.toString()
                                    "targetSdkVersion" -> targetSdk = aData.toString()
                                }
                                "uses-permission", "uses-permission-sdk-23" -> {
                                    if (aName == "name" && strVal.isNotBlank()) perms.add(strVal)
                                }
                                "application" -> when (aName) {
                                    "label" -> {
                                        if (aDataType == 0x01) appLabelResId = aData
                                        else if (strVal.isNotBlank()) appLabel = strVal
                                    }
                                    "icon" -> {
                                        if (aDataType == 0x03 && strVal.isNotBlank()) iconStr = strVal
                                    }
                                }
                            }
                            attrPos += attrSize.coerceAtLeast(20)
                        }
                    }
                }
            }
            pos += chunkSize
        }

        return ParsedAxml(pkg, verName, verCode, minSdk, targetSdk, appLabel, appLabelResId, iconStr, perms, act, srv, rcv, prv)
    }

    private fun resolveStringFromArsc(data: ByteArray, resId: Int): String? {
        if (data.size < 12) return null
        val targetPkg = (resId ushr 24) and 0xFF
        val targetType = (resId ushr 16) and 0xFF
        val targetEntry = resId and 0xFFFF

        val tableType = readU16(data, 0)
        if (tableType != 0x0002) return null
        val tableHeader = readU16(data, 2)
        val tableSize = readI32(data, 4)

        var globalStrings: List<String> = emptyList()
        var pos = tableHeader
        while (pos + 8 <= minOf(data.size, tableSize)) {
            val chunkType = readU16(data, pos)
            val chunkHeader = readU16(data, pos + 2)
            val chunkSize = readI32(data, pos + 4)
            if (chunkSize < 8 || pos + chunkSize > data.size) break

            if (chunkType == 0x0001 && globalStrings.isEmpty()) {
                globalStrings = parseStringPool(data, pos, chunkSize)
            } else if (chunkType == 0x0200) {
                val pkgId = readI32(data, pos + 8)
                if (pkgId == targetPkg) {
                    var pPos = pos + chunkHeader
                    val pkgEnd = pos + chunkSize
                    var fallbackMatch: String? = null
                    while (pPos + 8 <= pkgEnd) {
                        val subType = readU16(data, pPos)
                        val subHeader = readU16(data, pPos + 2)
                        val subSize = readI32(data, pPos + 4)
                        if (subSize < 8 || pPos + subSize > pkgEnd) break
                        if (subType == 0x0201) {
                            val typeId = data[pPos + 8].toInt() and 0xFF
                            if (typeId == targetType) {
                                val entryCount = readI32(data, pPos + 12)
                                val entriesStart = readI32(data, pPos + 16)
                                if (targetEntry in 0 until entryCount) {
                                    val offsetPos = pPos + subHeader + targetEntry * 4
                                    if (offsetPos + 4 <= pPos + subSize) {
                                        val entryOffset = readI32(data, offsetPos)
                                        if (entryOffset != -1) {
                                            val ePos = pPos + entriesStart + entryOffset
                                            if (ePos + 16 <= pPos + subSize) {
                                                val eSize = readU16(data, ePos)
                                                val eFlags = readU16(data, ePos + 2)
                                                if ((eFlags and 0x0001) == 0) {
                                                    val vPos = ePos + eSize
                                                    if (vPos + 8 <= pPos + subSize) {
                                                        val vType = data[vPos + 3].toInt() and 0xFF
                                                        val vData = readI32(data, vPos + 4)
                                                        if (vType == 0x03) {
                                                            val s = globalStrings.getOrNull(vData)
                                                            if (!s.isNullOrBlank()) {
                                                                val lang0 = data.getOrNull(pPos + 28)?.toInt()?.toChar() ?: '\u0000'
                                                                val lang1 = data.getOrNull(pPos + 29)?.toInt()?.toChar() ?: '\u0000'
                                                                if (lang0 == 'z' && lang1 == 'h') return s
                                                                if (fallbackMatch == null || (lang0 == '\u0000' && lang1 == '\u0000')) {
                                                                    fallbackMatch = s
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        pPos += subSize
                    }
                    if (fallbackMatch != null) return fallbackMatch
                }
            }
            pos += chunkSize
        }
        return null
    }

    private fun parseStringPool(data: ByteArray, start: Int, chunkSize: Int): List<String> {
        if (start + 28 > data.size) return emptyList()
        val stringCount = readI32(data, start + 8).coerceAtLeast(0)
        val flags = readI32(data, start + 16)
        val stringsStart = readI32(data, start + 20)
        val isUtf8 = (flags and 0x00000100) != 0
        val offsetsBase = start + 28
        val dataBase = start + stringsStart
        val chunkEnd = minOf(data.size, start + chunkSize)

        val result = ArrayList<String>(minOf(stringCount, 65536))
        for (i in 0 until stringCount) {
            val offPos = offsetsBase + i * 4
            if (offPos + 4 > chunkEnd) break
            val relOff = readI32(data, offPos)
            var p = dataBase + relOff
            if (p < dataBase || p >= chunkEnd) {
                result.add("")
                continue
            }
            if (isUtf8) {
                if (p < chunkEnd && (data[p].toInt() and 0x80) != 0) p += 2 else p += 1
                if (p >= chunkEnd) { result.add(""); continue }
                var byteLen = data[p].toInt() and 0x7F
                if ((data[p].toInt() and 0x80) != 0 && p + 1 < chunkEnd) {
                    byteLen = (byteLen shl 8) or (data[p + 1].toInt() and 0xFF)
                    p += 2
                } else {
                    p += 1
                }
                val safeLen = byteLen.coerceIn(0, (chunkEnd - p).coerceAtLeast(0))
                result.add(String(data, p, safeLen, Charsets.UTF_8))
            } else {
                if (p + 2 > chunkEnd) { result.add(""); continue }
                var charLen = readU16(data, p)
                if ((charLen and 0x8000) != 0 && p + 4 <= chunkEnd) {
                    charLen = ((charLen and 0x7FFF) shl 16) or readU16(data, p + 2)
                    p += 4
                } else {
                    p += 2
                }
                val safeByteLen = (charLen * 2).coerceIn(0, (chunkEnd - p).coerceAtLeast(0))
                result.add(String(data, p, safeByteLen, Charsets.UTF_16LE))
            }
        }
        return result
    }

    private fun readU16(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or ((b[off + 1].toInt() and 0xFF) shl 8)

    private fun readI32(b: ByteArray, off: Int): Int =
        (b[off].toInt() and 0xFF) or
            ((b[off + 1].toInt() and 0xFF) shl 8) or
            ((b[off + 2].toInt() and 0xFF) shl 16) or
            ((b[off + 3].toInt() and 0xFF) shl 24)

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { ins ->
            val buf = ByteArray(256 * 1024)
            var n: Int
            while (ins.read(buf).also { n = it } != -1) {
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun digestHex(alg: String, bytes: ByteArray): String =
        MessageDigest.getInstance(alg).digest(bytes).joinToString(":") { "%02X".format(it) }
}
