package com.lzu.vvsignin.data.storage

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

interface PhotoProvider {
    fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String): ByteArray?
}

/**
 * 本地宿舍照片兜底库：仅当某次晚点名开启 isPhoto=1 时使用。
 * 上传前进行轻微自然化重编码（缩放 + 亮度微调 + 轻量像素微噪 + 随机 JPEG 质量），
 * 自动剥离 EXIF 并避免每次上传的字节哈希完全相同。
 */
class PhotoLibrary(context: Context) : PhotoProvider {

    private val dir = File(context.filesDir, "sign_photos")

    fun list(): List<File> =
        dir.listFiles()?.filter { it.isFile && it.length() > 0 }?.sortedBy { it.name }.orEmpty()

    fun add(resolver: ContentResolver, uri: Uri): Boolean {
        dir.mkdirs()
        val bmp = decodeSampled(resolver, uri, maxSide = 1280) ?: return false
        return try {
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 86, out)
            val file = File(dir, "dorm_${System.currentTimeMillis()}_${Random.nextInt(100, 999)}.jpg")
            file.writeBytes(out.toByteArray())
            true
        } catch (_: Exception) {
            false
        } finally {
            bmp.recycle()
        }
    }

    fun remove(file: File): Boolean {
        val root = runCatching { dir.canonicalFile }.getOrNull() ?: return false
        val parent = runCatching { file.parentFile?.canonicalFile }.getOrNull() ?: return false
        return if (parent == root) file.delete() else false
    }

    fun clearAll() {
        dir.listFiles()?.forEach { runCatching { it.delete() } }
    }

    override fun pickPhotoJpeg(mode: PhotoPickMode, fixedName: String): ByteArray? {
        val files = list()
        if (files.isEmpty()) return null
        val chosen = when (mode) {
            PhotoPickMode.ROTATE -> {
                val dayNum = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()).toIntOrNull() ?: 0
                files[dayNum % files.size]
            }
            PhotoPickMode.FIXED -> {
                files.firstOrNull { it.name == fixedName } ?: files.first()
            }
            PhotoPickMode.RANDOM -> files.random()
        }
        val source = BitmapFactory.decodeFile(chosen.absolutePath) ?: return null
        return try {
            disturbAndCompress(source)
        } finally {
            source.recycle()
        }
    }

    private fun decodeSampled(resolver: ContentResolver, uri: Uri, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return null

        var sample = 1
        while (max(w, h) / sample > maxSide * 2) {
            sample *= 2
        }
        val decoded = resolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: return null

        val scale = maxSide.toFloat() / max(decoded.width, decoded.height).toFloat()
        if (scale >= 1f) return decoded
        val scaled = Bitmap.createScaledBitmap(
            decoded,
            max(1, (decoded.width * scale).roundToInt()),
            max(1, (decoded.height * scale).roundToInt()),
            true,
        )
        if (scaled != decoded) decoded.recycle()
        return scaled
    }

    private fun disturbAndCompress(src: Bitmap): ByteArray {
        val scale = 0.96f + Random.nextFloat() * 0.04f
        val targetW = max(64, (src.width * scale).roundToInt())
        val targetH = max(64, (src.height * scale).roundToInt())
        val scaled = Bitmap.createScaledBitmap(src, targetW, targetH, true)

        val outBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(outBmp)
            val brightness = (Random.nextFloat() - 0.5f) * 8f // [-4, +4]
            val contrast = 0.97f + Random.nextFloat() * 0.06f // [0.97, 1.03]
            val translate = (-0.5f * contrast + 0.5f) * 255f + brightness
            val cm = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(cm)
            }
            canvas.drawBitmap(scaled, 0f, 0f, paint)

            // 轻量传感器散粒噪声采样（低开销随机抖动若干像素避免重拷贝 OOM）
            val pixels = IntArray(targetW * targetH)
            outBmp.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
            val rng = Random.Default
            for (i in pixels.indices step 3) {
                val p = pixels[i]
                val delta = rng.nextInt(-2, 3)
                val r = min(255, max(0, Color.red(p) + delta))
                val g = min(255, max(0, Color.green(p) + delta))
                val b = min(255, max(0, Color.blue(p) + delta))
                pixels[i] = Color.rgb(r, g, b)
            }
            outBmp.setPixels(pixels, 0, targetW, 0, 0, targetW, targetH)

            val baos = ByteArrayOutputStream()
            val quality = rng.nextInt(76, 91)
            outBmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            return baos.toByteArray()
        } finally {
            if (scaled != src) scaled.recycle()
            outBmp.recycle()
        }
    }
}
