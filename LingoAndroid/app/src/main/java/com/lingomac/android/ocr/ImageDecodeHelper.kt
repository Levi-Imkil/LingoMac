package com.lingomac.android.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.max

object ImageDecodeHelper {
    private const val MAX_PIXELS = 12_000_000L
    private const val MAX_DIMENSION = 4096

    /**
     * Decodes a user-selected image URI while preserving full native resolution for regular
     * screenshots (including tall screenshots up to 4096px) and applying EXIF orientation.
     * Only downsamples extreme >12MP / >4096px photos to avoid OOM.
     */
    fun decodeUriForTranslation(context: Context, uri: Uri): ByteArray? = runCatching {
        val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
            stream.readBytes()
        } ?: return null
        if (rawBytes.isEmpty()) return null
        decodeBytesForTranslation(rawBytes)
    }.getOrNull()

    fun decodeBytesForTranslation(rawBytes: ByteArray): ByteArray? = runCatching {
        if (rawBytes.isEmpty()) return null

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOpts)

        val outW = boundsOpts.outWidth
        val outH = boundsOpts.outHeight
        if (outW <= 0 || outH <= 0) return null

        val sampleSize = computeInSampleSize(outW, outH)
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val decoded = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOpts) ?: return null

        val orientation = runCatching {
            ExifInterface(ByteArrayInputStream(rawBytes)).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val upright = applyExifOrientation(decoded, orientation)
        if (upright !== decoded) {
            decoded.recycle()
        }

        val out = ByteArrayOutputStream()
        if (max(upright.width, upright.height) <= 1920) {
            upright.compress(Bitmap.CompressFormat.PNG, 100, out)
        } else {
            upright.compress(Bitmap.CompressFormat.JPEG, 95, out)
        }
        upright.recycle()
        out.toByteArray()
    }.getOrNull()

    fun preferredMimeTypeForBytes(bytes: ByteArray): String {
        return if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() &&
            bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() &&
            bytes[3] == 0x47.toByte()
        ) {
            "image/png"
        } else {
            "image/jpeg"
        }
    }

    /**
     * Scales a bitmap only when uploading to a remote Vision LLM so local OCR stays at full resolution.
     */
    fun encodeBitmapForVisionApi(bitmap: Bitmap, maxDim: Int): ByteArray {
        val safeMax = maxDim.coerceAtLeast(1024)
        val longest = max(bitmap.width, bitmap.height)
        val scaled = if (longest > safeMax) {
            val ratio = safeMax.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true
            )
        } else {
            bitmap
        }
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 88, out)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        return out.toByteArray()
    }

    private fun computeInSampleSize(width: Int, height: Int): Int {
        var sample = 1
        var curW = width
        var curH = height
        while (curW.toLong() * curH.toLong() > MAX_PIXELS || max(curW, curH) > MAX_DIMENSION) {
            sample *= 2
            curW /= 2
            curH /= 2
        }
        return sample
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> {
                matrix.setRotate(180f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(-90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return runCatching {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        }.getOrDefault(bitmap)
    }
}
