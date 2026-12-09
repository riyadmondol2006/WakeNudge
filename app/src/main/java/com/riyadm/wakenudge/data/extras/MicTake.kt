package com.riyadm.wakenudge.data.extras

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules

/**
 * One take from the microphone for a recorded alarm sound: mono 16-bit, at most [RecordedSoundRules.MAX_SECONDS]. Used
 * only while the recorder sheet is on screen. [open] then [record] (blocking, on a background thread) until [stop] or the
 * limit; [stop] is safe from any thread and more than once, and returns at once. Nothing here is kept: the caller gets the
 * samples and decides.
 */
class MicTake(private val context: Context) {
    @Volatile private var running = false
    @Volatile private var record: AudioRecord? = null
    var sampleRate: Int = 0
        private set

    /** Opens the microphone. False without the permission, or when the phone refuses (another app holds it, say). */
    fun open(): Boolean {
        if (!granted()) return false
        for (rate in intArrayOf(44_100, 48_000, 16_000)) {
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) continue
            val r = try {
                if (!granted()) return false
                AudioRecord(MediaRecorder.AudioSource.MIC, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5 * 2))
            } catch (_: SecurityException) {
                return false
            } catch (_: Exception) {
                continue
            }
            if (r.state == AudioRecord.STATE_INITIALIZED) {
                val started = runCatching { r.startRecording(); r.recordingState == AudioRecord.RECORDSTATE_RECORDING }.getOrDefault(false)
                if (started) {
                    record = r
                    sampleRate = rate
                    running = true
                    return true
                }
            }
            runCatching { r.release() }
        }
        return false
    }

    /**
     * Reads until [stop] or the limit and returns what was heard. [onFrame] gets the meter level (0..1) and the samples so
     * far about every 50 ms. Always releases the microphone before it returns.
     */
    fun record(onFrame: (level: Float, samples: Int) -> Unit): ShortArray {
        val r = record ?: return ShortArray(0)
        val rate = sampleRate
        val buffer = ShortArray(RecordedSoundRules.maxSamples(rate))
        val frame = ShortArray(rate / 20)
        var filled = 0
        try {
            while (running && filled < buffer.size) {
                val n = r.read(frame, 0, minOf(frame.size, buffer.size - filled))
                if (n <= 0) break
                frame.copyInto(buffer, filled, 0, n)
                filled += n
                onFrame(RecordedSoundRules.meterLevel(frame, n), filled)
            }
        } finally {
            running = false
            runCatching { r.stop() }
            runCatching { r.release() }
            if (record === r) record = null
        }
        return buffer.copyOf(filled)
    }

    /** Stops listening now. */
    fun stop() {
        running = false
        record?.let { runCatching { it.stop() } }
    }

    private fun granted() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
}
