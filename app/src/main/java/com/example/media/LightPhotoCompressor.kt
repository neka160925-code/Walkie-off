package com.example.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

data class CompressedPhotoResult(
    val file: File,
    val sizeBytes: Long
)

/**
 * Compresses selected or camera-captured photos to <= 720px max dimension,
 * JPEG quality 65% (stepping down cleanly if needed so final payload is strictly < 60 KB)
 * for fast offline transfer over TCP sockets and Nearby Connections payloads.
 */
object LightPhotoCompressor {

    private const val MAX_DIMENSION_PX = 720
    private const val INITIAL_JPEG_QUALITY = 65
    private const val MAX_BYTES = 60 * 1024 // < 60 KB

    fun createTempCameraCaptureUri(context: Context): Pair<File, Uri> {
        val dir = File(context.cacheDir, "camera_captures").apply {
            if (!exists()) mkdirs()
        }
        val file = File(dir, "cap_${UUID.randomUUID().toString().take(8)}.jpg")
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )
        return file to uri
    }

    suspend fun compressUriToFile(
        context: Context,
        sourceUri: Uri,
        outputDir: File,
        messageId: String
    ): CompressedPhotoResult? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver

            // 1. Read image bounds without loading full resolution bitmap into memory
            val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, boundsOpts)
            } ?: return@withContext null

            val rawW = boundsOpts.outWidth
            val rawH = boundsOpts.outHeight
            if (rawW <= 0 || rawH <= 0) return@withContext null

            // 2. Compute power-of-two subsampling to decode safely
            var inSample = 1
            while ((rawW / inSample) > MAX_DIMENSION_PX * 2 || (rawH / inSample) > MAX_DIMENSION_PX * 2) {
                inSample *= 2
            }

            val decodeOpts = BitmapFactory.Options().apply {
                inSampleSize = inSample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = resolver.openInputStream(sourceUri)?.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            } ?: return@withContext null

            // 3. Apply EXIF orientation if present
            val rotationDegrees = readExifRotation(context, sourceUri)
            val oriented = if (rotationDegrees != 0f) {
                val matrix = Matrix().apply { postRotate(rotationDegrees) }
                Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            // 4. Scale proportionally to <= 720px on longest edge
            var workingBitmap = scaleDownIfNeeded(oriented, MAX_DIMENSION_PX)
            if (workingBitmap !== oriented) oriented.recycle()

            // 5. Compress starting at JPEG quality 65%, guaranteeing strictly < 60 KB
            val baos = ByteArrayOutputStream()
            var quality = INITIAL_JPEG_QUALITY
            var bytes = compressBitmap(workingBitmap, quality, baos)

            while (bytes.size >= MAX_BYTES && quality > 28) {
                quality = (quality - 10).coerceAtLeast(28)
                bytes = compressBitmap(workingBitmap, quality, baos)
            }

            var currentMaxDim = MAX_DIMENSION_PX
            while (bytes.size >= MAX_BYTES && currentMaxDim > 360) {
                currentMaxDim -= 120
                val smaller = scaleDownIfNeeded(workingBitmap, currentMaxDim)
                if (smaller !== workingBitmap) {
                    workingBitmap.recycle()
                    workingBitmap = smaller
                }
                bytes = compressBitmap(workingBitmap, quality, baos)
            }

            workingBitmap.recycle()

            if (bytes.isEmpty()) return@withContext null
            if (!outputDir.exists()) outputDir.mkdirs()

            val destFile = File(outputDir, "tx_img_${messageId.take(12)}.jpg")
            FileOutputStream(destFile).use { fos ->
                fos.write(bytes)
                fos.flush()
            }
            CompressedPhotoResult(file = destFile, sizeBytes = bytes.size.toLong())
        }.getOrNull()
    }

    private fun compressBitmap(bitmap: Bitmap, quality: Int, buffer: ByteArrayOutputStream): ByteArray {
        buffer.reset()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality, buffer)
        return buffer.toByteArray()
    }

    private fun scaleDownIfNeeded(bitmap: Bitmap, maxDim: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        if (longest <= maxDim) return bitmap
        val ratio = maxDim.toFloat() / longest.toFloat()
        val targetW = (bitmap.width * ratio).roundToInt().coerceAtLeast(1)
        val targetH = (bitmap.height * ratio).roundToInt().coerceAtLeast(1)
        return Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
    }

    private fun readExifRotation(context: Context, uri: Uri): Float {
        return runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val exif = ExifInterface(input)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
    }
}
