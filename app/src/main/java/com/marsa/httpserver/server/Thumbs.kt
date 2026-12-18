package com.marsa.httpserver.server

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

/** Thumbnail JPEG untuk foto dan video. Dibatasi 2 proses bersamaan agar RAM aman. */
object Thumbs {
    private val gate = Semaphore(2)
    private const val MAX = 320

    suspend fun make(ctx: Context, uri: Uri, video: Boolean): ByteArray? =
        gate.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    render(ctx, uri, video)
                } catch (e: Throwable) {
                    null
                }
            }
        }

    private fun render(ctx: Context, uri: Uri, video: Boolean): ByteArray? {
        val cr = ctx.contentResolver
        val matrix = Matrix()
        val src: Bitmap
        if (video) {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(ctx, uri)
                src = mmr.getFrameAtTime(1_000_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    ?: mmr.getFrameAtTime(0) ?: return null
            } finally {
                mmr.release()
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            val big = maxOf(bounds.outWidth, bounds.outHeight)
            while (big / sample > MAX * 2) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            src = cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            val orientation = try {
                cr.openInputStream(uri)?.use {
                    ExifInterface(it).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
                    )
                } ?: ExifInterface.ORIENTATION_NORMAL
            } catch (e: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                else -> {}
            }
        }
        val scale = MAX.toFloat() / maxOf(src.width, src.height)
        if (scale < 1f) matrix.postScale(scale, scale)
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
        val bos = ByteArrayOutputStream()
        out.compress(Bitmap.CompressFormat.JPEG, 78, bos)
        return bos.toByteArray()
    }
}
