package com.angitq.toolbox.core.tools

import java.awt.image.BufferedImage
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class ConfusionAlgorithm(val displayName: String, val defaultKey: String, val hint: String) {
    TOMATO("番茄混淆 (Hilbert 曲线)", "1.0", "密钥范围 0 < key <= 1.618，默认 1.0"),
    BLOCK("方块混淆 (32×32 块置换)", "0.666", "任意文本或数字密钥，默认 0.666"),
    ROW_PIXEL("行像素混淆 (MD5 行打乱)", "0.666", "任意文本或数字密钥，默认 0.666"),
    PER_PIXEL("逐像素混淆 (MD5 全像素)", "0.666", "任意文本或数字密钥，默认 0.666"),
    PIC_ENCRYPT_ROW("PicEncrypt 行打乱 (Logistic)", "0.666", "小数密钥 (0 < key < 1)，默认 0.666"),
    PIC_ENCRYPT_ROW_COL("PicEncrypt 行列打乱 (Logistic)", "0.666", "小数密钥 (0 < key < 1)，默认 0.666")
}

/**
 * Exact 1-to-1 JVM BufferedImage port of Android AngiTQ工具箱 `ImageConfusion.kt`.
 * All 6 algorithms are bit-for-bit interoperable between Android and Windows!
 */
object ImageConfusionEngine {

    private fun appendIntToDigest(md: MessageDigest, value: Int) {
        if (value == 0) {
            md.update('0'.code.toByte())
            return
        }
        var temp = value
        val digits = ByteArray(10)
        var count = 0
        while (temp > 0) {
            digits[count++] = ('0'.code + (temp % 10)).toByte()
            temp /= 10
        }
        for (idx in count - 1 downTo 0) {
            md.update(digits[idx])
        }
    }

    private fun shuffle(key: String, length: Int): IntArray {
        val len = length.coerceAtLeast(1)
        val arr = IntArray(len) { it }
        val md = MessageDigest.getInstance("MD5")
        val keyBytes = key.toByteArray(Charsets.UTF_8)
        for (i in len - 1 downTo 1) {
            md.reset()
            md.update(keyBytes)
            appendIntToDigest(md, i)
            val md5 = md.digest()

            val c0 = (md5[0].toInt() and 0xFF) ushr 4
            val c1 = (md5[0].toInt() and 0xFF) and 0x0F
            val c2 = (md5[1].toInt() and 0xFF) ushr 4
            val c3 = (md5[1].toInt() and 0xFF) and 0x0F
            val c4 = (md5[2].toInt() and 0xFF) ushr 4
            val c5 = (md5[2].toInt() and 0xFF) and 0x0F
            val c6 = (md5[3].toInt() and 0xFF) ushr 4

            val value = (c0 shl 24) or (c1 shl 20) or (c2 shl 16) or (c3 shl 12) or (c4 shl 8) or (c5 shl 4) or c6
            val rand = value % (i + 1)
            val tmp = arr[rand]
            arr[rand] = arr[i]
            arr[i] = tmp
        }
        return arr
    }

    private fun stableIndexSort(
        positions: IntArray,
        values: DoubleArray,
        temp: IntArray,
        left: Int,
        right: Int
    ) {
        if (left >= right) return
        val mid = (left + right) ushr 1
        stableIndexSort(positions, values, temp, left, mid)
        stableIndexSort(positions, values, temp, mid + 1, right)

        var i = left
        var j = mid + 1
        var k = left
        while (i <= mid && j <= right) {
            val idxA = positions[i]
            val idxB = positions[j]
            val vA = values[idxA]
            val vB = values[idxB]
            val cmp = when {
                vA.isNaN() && vB.isNaN() -> 0
                vA.isNaN() -> 1
                vB.isNaN() -> -1
                vA < vB -> -1
                vA > vB -> 1
                else -> 0
            }
            if (cmp <= 0) {
                temp[k++] = idxA
                i++
            } else {
                temp[k++] = idxB
                j++
            }
        }
        while (i <= mid) temp[k++] = positions[i++]
        while (j <= right) temp[k++] = positions[j++]
        System.arraycopy(temp, left, positions, left, right - left + 1)
    }

    private fun getLogisticSortedPositions(
        xStart: Double,
        size: Int,
        valuesBuf: DoubleArray,
        posBuf: IntArray,
        tempBuf: IntArray
    ): Double {
        val len = size.coerceAtLeast(1)
        var x = if (xStart.isNaN() || xStart.isInfinite() || xStart <= 0.0 || xStart >= 1.0) 0.666 else xStart
        valuesBuf[0] = x
        posBuf[0] = 0
        for (i in 1 until len) {
            x = 3.9999999 * x * (1.0 - x)
            if (x.isNaN() || x.isInfinite() || x <= 0.0 || x >= 1.0) {
                x = (i * 0.1234567) % 0.9 + 0.05
            }
            valuesBuf[i] = x
            posBuf[i] = i
        }
        val lastX = valuesBuf[len - 1]
        stableIndexSort(posBuf, valuesBuf, tempBuf, 0, len - 1)
        return lastX
    }

    fun processImage(
        image: BufferedImage,
        algorithm: ConfusionAlgorithm,
        key: String,
        decrypt: Boolean
    ): BufferedImage {
        return when (algorithm) {
            ConfusionAlgorithm.TOMATO -> tomatoScramble(image, key.toDoubleOrNull() ?: 1.0, decrypt)
            ConfusionAlgorithm.BLOCK -> blockScramble(image, key, decrypt)
            ConfusionAlgorithm.ROW_PIXEL -> rowPixelScramble(image, key, decrypt)
            ConfusionAlgorithm.PER_PIXEL -> perPixelScramble(image, key, decrypt)
            ConfusionAlgorithm.PIC_ENCRYPT_ROW -> picEncryptRowScramble(image, key.toDoubleOrNull() ?: 0.666, decrypt)
            ConfusionAlgorithm.PIC_ENCRYPT_ROW_COL -> picEncryptRowColumnScramble(image, key.toDoubleOrNull() ?: 0.666, decrypt)
        }
    }

    fun processImageFile(
        inputFile: File,
        outputFile: File,
        algorithm: ConfusionAlgorithm,
        key: String,
        decrypt: Boolean
    ): File {
        val src = ImageIO.read(inputFile) ?: throw IllegalArgumentException("无法读取图片: ${inputFile.name}")
        val result = processImage(src, algorithm, key, decrypt)
        outputFile.parentFile?.mkdirs()
        // Always write lossless PNG so pixel permutations can be reversed bit-for-bit
        ImageIO.write(result, "png", outputFile)
        return outputFile
    }

    // 1. TomatoScramble (番茄混淆) - Hilbert 2D curve cyclic shift
    fun tomatoScramble(image: BufferedImage, key: Double, decrypt: Boolean): BufferedImage {
        val w = image.width
        val h = image.height
        val pixelCount = w * h
        if (w <= 0 || h <= 0 || pixelCount <= 0) return image

        val validKey = if (key.isNaN() || key.isInfinite() || key <= 0.0 || key > 1.618) 1.0 else key
        var offset = (((sqrt(5.0) - 1.0) / 2.0) * pixelCount * validKey).roundToInt()
        offset = offset.coerceIn(0, (pixelCount - 1).coerceAtLeast(0))

        val pixels = IntArray(pixelCount)
        image.getRGB(0, 0, w, h, pixels, 0, w)

        val positions = IntArray(pixelCount)
        var pos = 0

        fun generate2d(x: Int, y: Int, ax: Int, ay: Int, bx: Int, by: Int) {
            val w2d = abs(ax + ay)
            val h2d = abs(bx + by)
            val dax = if (ax > 0) 1 else if (ax < 0) -1 else 0
            val day = if (ay > 0) 1 else if (ay < 0) -1 else 0
            val dbx = if (bx > 0) 1 else if (bx < 0) -1 else 0
            val dby = if (by > 0) 1 else if (by < 0) -1 else 0

            if (h2d == 1) {
                var currX = x
                var currY = y
                for (i in 0 until w2d) {
                    if (pos < pixelCount) {
                        positions[pos++] = (currX + currY * w).coerceIn(0, pixelCount - 1)
                    }
                    currX += dax
                    currY += day
                }
                return
            }
            if (w2d == 1) {
                var currX = x
                var currY = y
                for (i in 0 until h2d) {
                    if (pos < pixelCount) {
                        positions[pos++] = (currX + currY * w).coerceIn(0, pixelCount - 1)
                    }
                    currX += dbx
                    currY += dby
                }
                return
            }

            var ax2 = Math.floorDiv(ax, 2)
            var ay2 = Math.floorDiv(ay, 2)
            var bx2 = Math.floorDiv(bx, 2)
            var by2 = Math.floorDiv(by, 2)
            val w2 = abs(ax2 + ay2)
            val h2 = abs(bx2 + by2)

            if (2 * w2d > 3 * h2d) {
                if ((w2 and 1) == 1 && w2d > 2) {
                    ax2 += dax
                    ay2 += day
                }
                generate2d(x, y, ax2, ay2, bx, by)
                generate2d(x + ax2, y + ay2, ax - ax2, ay - ay2, bx, by)
            } else {
                if ((h2 and 1) == 1 && h2d > 2) {
                    bx2 += dbx
                    by2 += dby
                }
                generate2d(x, y, bx2, by2, ax2, ay2)
                generate2d(x + bx2, y + by2, ax, ay, bx - bx2, by - by2)
                generate2d(x + (ax - dax) + (bx2 - dbx), y + (ay - day) + (by2 - dby), -bx2, -by2, -(ax - ax2), -(ay - ay2))
            }
        }

        if (w >= h) generate2d(0, 0, w, 0, 0, h) else generate2d(0, 0, 0, h, w, 0)
        while (pos < pixelCount) {
            positions[pos] = pos
            pos++
        }

        val loopPosition = (pixelCount - offset).coerceIn(0, pixelCount)
        val newPixels = IntArray(pixelCount)
        if (!decrypt) {
            for (i in 0 until loopPosition) newPixels[positions[i + offset]] = pixels[positions[i]]
            for (i in loopPosition until pixelCount) newPixels[positions[i - loopPosition]] = pixels[positions[i]]
        } else {
            for (i in 0 until loopPosition) newPixels[positions[i]] = pixels[positions[i + offset]]
            for (i in loopPosition until pixelCount) newPixels[positions[i]] = pixels[positions[i - loopPosition]]
        }

        return BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, w, h, newPixels, 0, w)
        }
    }

    // 2. BlockScramble (方块混淆) - 32x32 block grid MD5 permutation
    fun blockScramble(image: BufferedImage, key: String, decrypt: Boolean, xBlockCount: Int = 32, yBlockCount: Int = 32): BufferedImage {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return image
        val keyStr = key.ifEmpty { "0.666" }
        val xb = xBlockCount.coerceAtLeast(1)
        val yb = yBlockCount.coerceAtLeast(1)

        val xArray = shuffle(keyStr, xb)
        val yArray = shuffle(keyStr, yb)

        val newWidth = if (width % xb > 0) width + xb - width % xb else width
        val newHeight = if (height % yb > 0) height + yb - height % yb else height
        val blockWidth = (newWidth / xb).coerceAtLeast(1)
        val blockHeight = (newHeight / yb).coerceAtLeast(1)

        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        val newPixels = IntArray(newWidth * newHeight)

        if (!decrypt) {
            for (j in 0 until newHeight) {
                val destRowOffset = j * newWidth
                val blockY = j / blockHeight
                val xBlockVal = xArray[blockY % xb]
                for (i in 0 until newWidth) {
                    var n = j
                    var m = (xBlockVal * blockWidth + i) % newWidth
                    m = xArray[(m / blockWidth) % xb] * blockWidth + m % blockWidth
                    n = (yArray[(m / blockWidth) % yb] * blockHeight + n) % newHeight
                    n = yArray[(n / blockHeight) % yb] * blockHeight + n % blockHeight
                    val srcX = (m % width + width) % width
                    val srcY = (n % height + height) % height
                    val srcIdx = srcX + srcY * width
                    if (srcIdx in pixels.indices) newPixels[destRowOffset + i] = pixels[srcIdx]
                }
            }
        } else {
            for (j in 0 until newHeight) {
                val blockY = j / blockHeight
                val xBlockVal = xArray[blockY % xb]
                val srcXBase = (j % height + height) % height
                for (i in 0 until newWidth) {
                    var n = j
                    var m = (xBlockVal * blockWidth + i) % newWidth
                    m = xArray[(m / blockWidth) % xb] * blockWidth + m % blockWidth
                    n = (yArray[(m / blockWidth) % yb] * blockHeight + n) % newHeight
                    n = yArray[(n / blockHeight) % yb] * blockHeight + n % blockHeight
                    val destX = (m % newWidth + newWidth) % newWidth
                    val destY = (n % newHeight + newHeight) % newHeight
                    val srcX = (i % width + width) % width
                    val destIdx = destX + destY * newWidth
                    val srcIdx = srcX + srcXBase * width
                    if (destIdx in newPixels.indices && srcIdx in pixels.indices) newPixels[destIdx] = pixels[srcIdx]
                }
            }
        }

        return BufferedImage(newWidth, newHeight, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, newWidth, newHeight, newPixels, 0, newWidth)
        }
    }

    // 3. RowPixelScramble (行像素混淆)
    fun rowPixelScramble(image: BufferedImage, key: String, decrypt: Boolean): BufferedImage {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return image
        val xArray = shuffle(key.ifEmpty { "0.666" }, width)

        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        val newPixels = IntArray(width * height)

        if (!decrypt) {
            for (j in 0 until height) {
                val rowX = xArray[j % width]
                val offset = j * width
                for (i in 0 until width) {
                    val m = xArray[(rowX + i) % width]
                    newPixels[offset + i] = pixels[offset + m]
                }
            }
        } else {
            for (j in 0 until height) {
                val rowX = xArray[j % width]
                val offset = j * width
                for (i in 0 until width) {
                    val m = xArray[(rowX + i) % width]
                    newPixels[offset + m] = pixels[offset + i]
                }
            }
        }

        return BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, width, height, newPixels, 0, width)
        }
    }

    // 4. PerPixelScramble (逐像素混淆)
    fun perPixelScramble(image: BufferedImage, key: String, decrypt: Boolean): BufferedImage {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return image
        val keyStr = key.ifEmpty { "0.666" }
        val xArray = shuffle(keyStr, width)
        val yArray = shuffle(keyStr, height)

        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        val newPixels = IntArray(width * height)

        if (!decrypt) {
            for (j in 0 until height) {
                val rowX = xArray[j % width]
                val destOffset = j * width
                for (i in 0 until width) {
                    val m = xArray[(rowX + i) % width]
                    val rowY = yArray[m % height]
                    val n = yArray[(rowY + j) % height]
                    newPixels[destOffset + i] = pixels[m + n * width]
                }
            }
        } else {
            for (j in 0 until height) {
                val rowX = xArray[j % width]
                val srcOffset = j * width
                for (i in 0 until width) {
                    val m = xArray[(rowX + i) % width]
                    val rowY = yArray[m % height]
                    val n = yArray[(rowY + j) % height]
                    newPixels[m + n * width] = pixels[srcOffset + i]
                }
            }
        }

        return BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, width, height, newPixels, 0, width)
        }
    }

    // 5. PicEncryptRowScramble (PicEncrypt 行打乱)
    fun picEncryptRowScramble(image: BufferedImage, key: Double, decrypt: Boolean): BufferedImage {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return image
        val validKey = if (key.isNaN() || key.isInfinite() || key <= 0.0 || key >= 1.0) 0.666 else key

        val valuesBuf = DoubleArray(width)
        val posBuf = IntArray(width)
        val tempBuf = IntArray(width)
        getLogisticSortedPositions(validKey, width, valuesBuf, posBuf, tempBuf)

        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        val newPixels = IntArray(width * height)

        if (!decrypt) {
            for (j in 0 until height) {
                val offset = j * width
                for (i in 0 until width) newPixels[offset + i] = pixels[offset + posBuf[i]]
            }
        } else {
            for (j in 0 until height) {
                val offset = j * width
                for (i in 0 until width) newPixels[offset + posBuf[i]] = pixels[offset + i]
            }
        }

        return BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, width, height, newPixels, 0, width)
        }
    }

    // 6. PicEncryptRowColumnScramble (PicEncrypt 行列打乱)
    fun picEncryptRowColumnScramble(image: BufferedImage, key: Double, decrypt: Boolean): BufferedImage {
        val width = image.width
        val height = image.height
        if (width <= 0 || height <= 0) return image
        val validKey = if (key.isNaN() || key.isInfinite() || key <= 0.0 || key >= 1.0) 0.666 else key

        val maxDim = maxOf(width, height)
        val valuesBuf = DoubleArray(maxDim)
        val posBuf = IntArray(maxDim)
        val tempBuf = IntArray(maxDim)

        val pixels = IntArray(width * height)
        image.getRGB(0, 0, width, height, pixels, 0, width)
        val newPixels = pixels.clone()

        if (!decrypt) {
            var x = validKey
            for (j in 0 until height) {
                x = getLogisticSortedPositions(x, width, valuesBuf, posBuf, tempBuf)
                val offset = j * width
                for (i in 0 until width) pixels[offset + i] = newPixels[offset + posBuf[i]]
            }
            x = validKey
            for (i in 0 until width) {
                x = getLogisticSortedPositions(x, height, valuesBuf, posBuf, tempBuf)
                for (j in 0 until height) newPixels[i + j * width] = pixels[i + posBuf[j] * width]
            }
        } else {
            var x = validKey
            for (i in 0 until width) {
                x = getLogisticSortedPositions(x, height, valuesBuf, posBuf, tempBuf)
                for (j in 0 until height) pixels[i + posBuf[j] * width] = newPixels[i + j * width]
            }
            x = validKey
            for (j in 0 until height) {
                x = getLogisticSortedPositions(x, width, valuesBuf, posBuf, tempBuf)
                val offset = j * width
                for (i in 0 until width) newPixels[offset + posBuf[i]] = pixels[offset + i]
            }
        }

        return BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB).apply {
            setRGB(0, 0, width, height, newPixels, 0, width)
        }
    }
}
