package com.danieldk.splatevpn.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

/** Copies and downscales a user-selected gallery image into app-private storage. */
object WallpaperStore {
    private const val MAX_DIMENSION = 1920
    private const val FILE_NAME = "custom_wallpaper.jpg"

    fun wallpaperFile(context: Context): File = File(context.filesDir, FILE_NAME)

    private fun readExifOrientation(context: Context, uri: Uri): Int = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ExifInterface(stream).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    private fun applyExifOrientation(source: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return source
        }
        return runCatching {
            val transformed = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (transformed !== source) source.recycle()
            transformed
        }.getOrDefault(source)
    }

    suspend fun importFromUri(context: Context, uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            val orientation = readExifOrientation(context, uri)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > MAX_DIMENSION) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val rawDecoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, decodeOpts)
            } ?: return@withContext null
            val decoded = applyExifOrientation(rawDecoded, orientation)

            val target = wallpaperFile(context)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            try {
                tmp.outputStream().use { out ->
                    decoded.compress(Bitmap.CompressFormat.JPEG, 88, out)
                }
                if (target.exists()) target.delete()
                if (!tmp.renameTo(target)) {
                    tmp.copyTo(target, overwrite = true)
                    tmp.delete()
                }
            } finally {
                decoded.recycle()
                if (tmp.exists()) tmp.delete()
            }
            // Append timestamp query suffix so Compose remember(path) reloads updated images.
            "${target.absolutePath}?t=${System.currentTimeMillis()}"
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    fun clear(context: Context) {
        runCatching { wallpaperFile(context).delete() }
    }

    fun resolveReadableFile(storedPath: String): File? {
        val raw = storedPath.substringBefore('?').trim()
        if (raw.isEmpty()) return null
        val file = File(raw)
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Extracts up to 4 vibrant accent colors from a wallpaper image without external dependencies.
     */
    suspend fun extractPaletteColors(storedPath: String): List<Int> = withContext(Dispatchers.IO) {
        val file = resolveReadableFile(storedPath) ?: return@withContext emptyList()
        try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 16 }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return@withContext emptyList()
            try {
                val buckets = LinkedHashMap<Int, Int>()
                val hsv = FloatArray(3)
                val stepX = (bmp.width / 24).coerceAtLeast(1)
                val stepY = (bmp.height / 24).coerceAtLeast(1)
                var y = 0
                while (y < bmp.height) {
                    var x = 0
                    while (x < bmp.width) {
                        val pixel = bmp.getPixel(x, y)
                        android.graphics.Color.colorToHSV(pixel, hsv)
                        // Favor vivid, readable accent colors (not near-black or washed-out gray)
                        if (hsv[1] >= 0.28f && hsv[2] in 0.28f..0.95f) {
                            val qH = ((hsv[0] / 30f).toInt() * 30).toFloat()
                            val qS = (hsv[1].coerceIn(0.45f, 0.85f))
                            val qV = (hsv[2].coerceIn(0.55f, 0.92f))
                            val quantized = android.graphics.Color.HSVToColor(floatArrayOf(qH, qS, qV))
                            buckets[quantized] = (buckets[quantized] ?: 0) + 1
                        }
                        x += stepX
                    }
                    y += stepY
                }
                buckets.entries
                    .sortedByDescending { it.value }
                    .map { it.key }
                    .distinct()
                    .take(4)
            } finally {
                bmp.recycle()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
}
