package com.riyadm.wakenudge.data.extras

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.extras.RingPictureRules
import com.riyadm.wakenudge.domain.model.RingBackgrounds
import com.riyadm.wakenudge.domain.repository.AlarmRepository
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The alarms' own pictures: copies in the app's private files ([RingBackgrounds.DIR]), made from a picture the user chose
 * in the system photo picker. A copy is downscaled and re-encoded, so the original's size, format and metadata (location
 * included) never come along. Every call works off the main thread and fails to null or false, never to an exception.
 *
 * The folder is in credential-protected storage: before the first unlock after a restart it cannot be read, and the ring
 * screen then shows without the picture.
 */
// The platform ExifInterface reads a stream fine from API 24 and minSdk is 26: no extra library for one tag.
@SuppressLint("ExifInterface")
@Singleton
class RingPictureStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val alarms: AlarmRepository,
    private val time: TimeSource,
    private val diagnostics: DiagnosticsLog,
) {
    private val dir: File get() = File(context.filesDir, RingBackgrounds.DIR)

    /** The file for [name], or null when the name is not one this app makes. */
    fun file(name: String?): File? = name?.takeIf { RingBackgrounds.isValidName(it) }?.let { File(dir, it) }

    suspend fun exists(name: String?): Boolean = withContext(Dispatchers.IO) { runCatching { file(name)?.isFile == true }.getOrDefault(false) }

    /** Copies the picture at [uri] in, at most [RingPictureRules.MAX_LONG_SIDE] on its long side, and returns its new name. */
    suspend fun import(uri: Uri): String? = withContext(Dispatchers.IO) {
        var decoded: Bitmap? = null
        var finished: Bitmap? = null
        try {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } ?: return@withContext null
            val target = RingPictureRules.storedSize(bounds.outWidth, bounds.outHeight) ?: return@withContext null
            val options = BitmapFactory.Options().apply {
                inSampleSize = RingPictureRules.sampleSize(bounds.outWidth, bounds.outHeight, target.width, target.height)
            }
            decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return@withContext null
            val orientation = runCatching { resolver.openInputStream(uri)?.use(::exifOrientation) }.getOrNull() ?: android.media.ExifInterface.ORIENTATION_NORMAL
            finished = scaledAndTurned(decoded, target, orientation)
            val name = RingPictureRules.newName()
            val folder = dir
            if (!folder.isDirectory && !folder.mkdirs()) return@withContext null
            // Written under a name no alarm can hold, then renamed: a copy cut short is never taken for a picture.
            val partial = File(folder, name.substringBeforeLast('.') + ".tmp")
            FileOutputStream(partial).use { out ->
                if (!finished.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, out)) return@withContext null.also { partial.delete() }
                out.fd.sync()
            }
            if (!partial.renameTo(File(folder, name))) return@withContext null.also { partial.delete() }
            name
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            // OutOfMemoryError included: a picture that cannot be copied is simply not used.
            diagnostics.warn("Picture", "a chosen picture could not be copied: ${t.javaClass.simpleName}")
            null
        } finally {
            if (finished !== decoded) finished?.recycle()
            decoded?.recycle()
        }
    }

    /**
     * Decodes [name] for a [width] x [height] area it will be cropped to fill, at no more than about twice that many pixels.
     * Null when the file is missing, unreadable (locked storage) or not a picture.
     */
    suspend fun load(name: String?, width: Int, height: Int): Bitmap? = withContext(Dispatchers.IO) {
        try {
            val file = file(name)?.takeIf { it.isFile } ?: return@withContext null
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
            val options = BitmapFactory.Options().apply {
                inSampleSize = RingPictureRules.sampleSize(bounds.outWidth, bounds.outHeight, width, height)
            }
            BitmapFactory.decodeFile(file.path, options)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            diagnostics.warn("Picture", "an alarm picture could not be shown: ${t.javaClass.simpleName}")
            null
        }
    }

    /** Deletes a copy this editor made and never saved. */
    suspend fun discard(name: String?) {
        withContext(Dispatchers.IO) { runCatching { file(name)?.delete() } }
    }

    /** Deletes [name] unless some alarm still uses it (a duplicated alarm shares its picture). */
    suspend fun deleteIfUnused(name: String?) {
        if (!RingBackgrounds.isValidName(name)) return
        withContext(Dispatchers.IO) {
            runCatching {
                if (alarms.getAlarms().none { it.ringBackground == name }) file(name)?.delete()
            }
        }
    }

    /**
     * Deletes what [RingPictureRules.toDelete] says can go, given the names alarms use now and those they [dropped] since
     * the last look. Returns how many went.
     */
    suspend fun sweep(referenced: Set<String>, dropped: Set<String>): Int = withContext(Dispatchers.IO) {
        try {
            val files = dir.listFiles()?.filter { it.isFile } ?: return@withContext 0
            val stored = files.map { RingPictureRules.StoredFile(it.name, it.lastModified()) }
            val doomed = RingPictureRules.toDelete(stored, referenced, dropped, time.nowMillis()).toSet()
            files.count { it.name in doomed && it.delete() }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            diagnostics.warn("Picture", "cleaning up alarm pictures failed: ${t.javaClass.simpleName}")
            0
        }
    }

    private fun exifOrientation(input: InputStream): Int =
        android.media.ExifInterface(input).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_NORMAL)

    /** [source] at [target] (its stored size before turning), turned and mirrored the way the camera said it was held. */
    private fun scaledAndTurned(source: Bitmap, target: RingPictureRules.Size, orientation: Int): Bitmap {
        val matrix = Matrix()
        matrix.setScale(target.width.toFloat() / source.width, target.height.toFloat() / source.height)
        when (orientation) {
            android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            android.media.ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            android.media.ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(-90f); matrix.postScale(-1f, 1f) }
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(-90f)
        }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    private companion object {
        const val JPEG_QUALITY = 85
    }
}
