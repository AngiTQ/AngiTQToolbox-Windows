package com.angitq.toolbox.core.tools

import org.apache.commons.imaging.Imaging
import org.apache.commons.imaging.formats.jpeg.JpegImageMetadata
import org.apache.commons.imaging.formats.jpeg.exif.ExifRewriter
import org.apache.commons.imaging.formats.tiff.constants.ExifTagConstants
import org.apache.commons.imaging.formats.tiff.constants.TiffTagConstants
import org.apache.commons.imaging.formats.tiff.write.TiffOutputSet
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributeView
import java.nio.file.attribute.FileTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO

data class ExifSummary(
    val file: File,
    val width: Int,
    val height: Int,
    val dateTimeOriginal: String,
    val make: String,
    val model: String,
    val software: String,
    val gpsLat: Double?,
    val gpsLon: Double?,
    val hasGps: Boolean,
    val isJpegEditable: Boolean,
    val lastModifiedMillis: Long
)

/**
 * Pure-JVM EXIF metadata viewer, lossless JPEG EXIF editor, GPS privacy stripper, and file timestamp fixer.
 */
object ExifToolEngine {

    private val EXIF_DATE_FMT = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT)

    fun readSummary(file: File): ExifSummary {
        val ext = file.extension.lowercase(Locale.ROOT)
        val isJpeg = ext == "jpg" || ext == "jpeg"
        var width = 0
        var height = 0
        var dateOrig = ""
        var make = ""
        var model = ""
        var software = ""
        var gpsLat: Double? = null
        var gpsLon: Double? = null

        runCatching {
            val info = Imaging.getImageInfo(file)
            width = info.width
            height = info.height
        }.onFailure {
            runCatching {
                val img = ImageIO.read(file)
                if (img != null) {
                    width = img.width
                    height = img.height
                }
            }
        }

        runCatching {
            val meta = Imaging.getMetadata(file)
            val jpegMeta = meta as? JpegImageMetadata
            val exif = jpegMeta?.exif
            if (exif != null) {
                dateOrig = exif.getFieldValue(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL)?.firstOrNull()?.trim().orEmpty()
                    .ifBlank { exif.getFieldValue(TiffTagConstants.TIFF_TAG_DATE_TIME)?.firstOrNull()?.trim().orEmpty() }
                make = exif.getFieldValue(TiffTagConstants.TIFF_TAG_MAKE)?.firstOrNull()?.trim().orEmpty()
                model = exif.getFieldValue(TiffTagConstants.TIFF_TAG_MODEL)?.firstOrNull()?.trim().orEmpty()
                software = exif.getFieldValue(TiffTagConstants.TIFF_TAG_SOFTWARE)?.firstOrNull()?.trim().orEmpty()
                val gps = exif.gpsInfo
                if (gps != null) {
                    gpsLat = gps.latitudeAsDegreesNorth
                    gpsLon = gps.longitudeAsDegreesEast
                }
            }
        }

        return ExifSummary(
            file = file,
            width = width,
            height = height,
            dateTimeOriginal = dateOrig,
            make = make,
            model = model,
            software = software,
            gpsLat = gpsLat,
            gpsLon = gpsLon,
            hasGps = gpsLat != null && gpsLon != null,
            isJpegEditable = isJpeg,
            lastModifiedMillis = file.lastModified()
        )
    }

    fun editJpegExif(
        file: File,
        dateTimeOriginal: String? = null,
        make: String? = null,
        model: String? = null,
        software: String? = null
    ): Boolean {
        val ext = file.extension.lowercase(Locale.ROOT)
        require(ext == "jpg" || ext == "jpeg") { "无损 EXIF 写入仅支持 JPEG (.jpg/.jpeg) 图片" }

        val jpegMeta = runCatching { Imaging.getMetadata(file) as? JpegImageMetadata }.getOrNull()
        val outputSet = jpegMeta?.exif?.outputSet ?: TiffOutputSet()
        val rootDir = outputSet.orCreateRootDirectory
        val exifDir = outputSet.orCreateExifDirectory

        if (dateTimeOriginal != null) {
            exifDir.removeField(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL)
            exifDir.removeField(ExifTagConstants.EXIF_TAG_DATE_TIME_DIGITIZED)
            rootDir.removeField(TiffTagConstants.TIFF_TAG_DATE_TIME)
            if (dateTimeOriginal.isNotBlank()) {
                exifDir.add(ExifTagConstants.EXIF_TAG_DATE_TIME_ORIGINAL, dateTimeOriginal.trim())
                exifDir.add(ExifTagConstants.EXIF_TAG_DATE_TIME_DIGITIZED, dateTimeOriginal.trim())
                rootDir.add(TiffTagConstants.TIFF_TAG_DATE_TIME, dateTimeOriginal.trim())
            }
        }
        if (make != null) {
            rootDir.removeField(TiffTagConstants.TIFF_TAG_MAKE)
            if (make.isNotBlank()) rootDir.add(TiffTagConstants.TIFF_TAG_MAKE, make.trim())
        }
        if (model != null) {
            rootDir.removeField(TiffTagConstants.TIFF_TAG_MODEL)
            if (model.isNotBlank()) rootDir.add(TiffTagConstants.TIFF_TAG_MODEL, model.trim())
        }
        if (software != null) {
            rootDir.removeField(TiffTagConstants.TIFF_TAG_SOFTWARE)
            if (software.isNotBlank()) rootDir.add(TiffTagConstants.TIFF_TAG_SOFTWARE, software.trim())
        }

        val temp = File(file.parentFile, ".tmp_exif_${System.currentTimeMillis()}_${file.name}")
        try {
            BufferedOutputStream(FileOutputStream(temp)).use { out ->
                ExifRewriter().updateExifMetadataLossless(file, out, outputSet)
            }
            val origMod = file.lastModified()
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            file.setLastModified(origMod)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun stripGps(file: File): Boolean {
        val ext = file.extension.lowercase(Locale.ROOT)
        require(ext == "jpg" || ext == "jpeg") { "无损清除 GPS 仅支持 JPEG 图片" }
        val jpegMeta = runCatching { Imaging.getMetadata(file) as? JpegImageMetadata }.getOrNull()
        val outputSet = jpegMeta?.exif?.outputSet ?: return false
        val gpsDir = outputSet.gpsDirectory ?: return false
        gpsDir.fields.toList().forEach { field -> gpsDir.removeField(field.tagInfo) }
        val temp = File(file.parentFile, ".tmp_gps_${System.currentTimeMillis()}_${file.name}")
        try {
            BufferedOutputStream(FileOutputStream(temp)).use { out ->
                ExifRewriter().updateExifMetadataLossless(file, out, outputSet)
            }
            val origMod = file.lastModified()
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            file.setLastModified(origMod)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun stripAllExif(file: File): Boolean {
        val ext = file.extension.lowercase(Locale.ROOT)
        require(ext == "jpg" || ext == "jpeg") { "无损清除全部 EXIF 仅支持 JPEG 图片" }
        val temp = File(file.parentFile, ".tmp_noexif_${System.currentTimeMillis()}_${file.name}")
        try {
            BufferedOutputStream(FileOutputStream(temp)).use { out ->
                ExifRewriter().removeExifMetadata(file, out)
            }
            val origMod = file.lastModified()
            Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            file.setLastModified(origMod)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun copyExif(source: File, target: File): Boolean {
        val srcMeta = Imaging.getMetadata(source) as? JpegImageMetadata
            ?: throw IllegalStateException("源图片不包含可读取的 JPEG EXIF 数据")
        val outputSet = srcMeta.exif?.outputSet
            ?: throw IllegalStateException("源图片 EXIF 字段为空")
        val temp = File(target.parentFile, ".tmp_cpexif_${System.currentTimeMillis()}_${target.name}")
        try {
            BufferedOutputStream(FileOutputStream(temp)).use { out ->
                ExifRewriter().updateExifMetadataLossless(target, out, outputSet)
            }
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return true
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    fun fixFileDate(file: File, epochMillis: Long): Boolean {
        val ft = FileTime.fromMillis(epochMillis)
        runCatching {
            val view = Files.getFileAttributeView(file.toPath(), BasicFileAttributeView::class.java)
            view?.setTimes(ft, ft, ft)
        }
        return file.setLastModified(epochMillis)
    }

    fun syncFileDateFromExif(file: File): Boolean {
        val summary = readSummary(file)
        if (summary.dateTimeOriginal.isBlank()) return false
        val parsed = synchronized(EXIF_DATE_FMT) {
            runCatching { EXIF_DATE_FMT.parse(summary.dateTimeOriginal) }.getOrNull()
        } ?: return false
        return fixFileDate(file, parsed.time)
    }

    fun writeExifDateFromFileModified(file: File): Boolean {
        val dateStr = synchronized(EXIF_DATE_FMT) { EXIF_DATE_FMT.format(Date(file.lastModified())) }
        return editJpegExif(file, dateTimeOriginal = dateStr)
    }
}
