package de.roeber.lh2gpx

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.max

/** [taken] and [place] come from the photo itself. Missing values stay missing, nothing is made up. */
class PreparedPhoto(val jpeg: ByteArray, val taken: Long?, val place: Pair<Double, Double>?)

object PhotoHelper {
    /** Scales to at most 1600 px, turns the picture upright and removes all metadata from the file. */
    fun prepare(context: Context, uri: Uri, maxEdge: Int = 1600): PreparedPhoto? {
        val exif = runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > maxEdge * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null

        val matrix = Matrix()
        val longest = max(decoded.width, decoded.height)
        if (longest > maxEdge) (maxEdge.toFloat() / longest).let { matrix.postScale(it, it) }
        if (exif?.isFlipped == true) matrix.postScale(-1f, 1f)
        exif?.rotationDegrees?.takeIf { it != 0 }?.let { matrix.postRotate(it.toFloat()) }
        val upright = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        val out = ByteArrayOutputStream()
        upright.compress(Bitmap.CompressFormat.JPEG, 85, out)
        if (upright !== decoded) decoded.recycle()
        upright.recycle()
        val place = exif?.latLong?.takeIf { it.size == 2 && (it[0] != 0.0 || it[1] != 0.0) }?.let { it[0] to it[1] }
        return PreparedPhoto(out.toByteArray(), exif?.let(::taken), place)
    }

    private fun taken(exif: ExifInterface): Long? = parseTaken(
        exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME),
        exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME)
    )

    fun parseTaken(text: String?, offset: String?): Long? = runCatching {
        val local = LocalDateTime.parse(requireNotNull(text).trim(), DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss"))
        val zone = offset?.trim()?.takeIf { it.isNotEmpty() }?.let { ZoneOffset.of(it) } ?: ZoneId.systemDefault()
        local.atZone(zone).toInstant().toEpochMilli().takeIf { it > 0 && it < System.currentTimeMillis() + 86_400_000 }
    }.getOrNull()
}
