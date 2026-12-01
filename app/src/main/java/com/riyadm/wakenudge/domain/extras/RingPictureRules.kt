package com.riyadm.wakenudge.domain.extras

import com.riyadm.wakenudge.domain.model.RingBackgrounds
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * The pure rules behind an alarm's own picture: what a copy is called, how big it is kept and decoded, and which copies
 * can go. The files themselves are handled by RingPictureStore.
 */
object RingPictureRules {
    /** The long side a picture is kept at: sharp on a phone screen, small on disk. */
    const val MAX_LONG_SIDE = 1600

    /** A copy no alarm has used yet is kept this long, since an open editor may be about to save it. */
    const val NEW_FILE_GRACE_MS = 24L * 60 * 60 * 1000

    data class Size(val width: Int, val height: Int)
    data class StoredFile(val name: String, val modifiedAt: Long)

    private const val HEX = "0123456789abcdef"

    /** A random name that [RingBackgrounds.isValidName] accepts: 32 hex digits, so two copies never meet. */
    fun newName(random: Random = Random.Default): String =
        buildString { repeat(32) { append(HEX[random.nextInt(16)]) }; append(".jpg") }

    /** The size a [width] x [height] picture is kept at: [maxLongSide] at most on its long side, never enlarged. */
    fun storedSize(width: Int, height: Int, maxLongSide: Int = MAX_LONG_SIDE): Size? {
        if (width <= 0 || height <= 0) return null
        val long = max(width, height)
        if (long <= maxLongSide) return Size(width, height)
        val scale = maxLongSide.toDouble() / long
        return Size(max(1, (width * scale).roundToInt()), max(1, (height * scale).roundToInt()))
    }

    /**
     * The largest power-of-two step to decode a [width] x [height] picture at that still gives at least [minWidth] x
     * [minHeight], the size it is shown at (cropped to fill), so a big picture never costs more memory than the screen.
     */
    fun sampleSize(width: Int, height: Int, minWidth: Int, minHeight: Int): Int {
        if (width <= 0 || height <= 0 || minWidth <= 0 || minHeight <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= minWidth && height / (sample * 2) >= minHeight) sample *= 2
        return sample
    }

    /** Names an earlier look found in use that this one does not: their alarm was deleted or given another picture. */
    fun dropped(before: Set<String>, now: Set<String>): Set<String> = before - now

    /**
     * Which of [files] can be deleted. Nothing any alarm uses ([referenced]) is touched, even when two alarms share a copy
     * (a duplicated alarm does). A copy that was in use and no longer is ([droppedSinceLastLook]) goes now; any other
     * unused file, including a half-written one, only once it is [NEW_FILE_GRACE_MS] old, so a picture just chosen in an
     * open editor is safe. A file dated in the future (the clock was moved back) is kept.
     */
    fun toDelete(files: List<StoredFile>, referenced: Set<String>, droppedSinceLastLook: Set<String>, now: Long): List<String> =
        files.filter { f ->
            when {
                f.name in referenced -> false
                f.name in droppedSinceLastLook -> true
                f.modifiedAt > now -> false
                else -> now - f.modifiedAt >= NEW_FILE_GRACE_MS
            }
        }.map { it.name }
}
