package com.riyadm.wakenudge.data.extras

import android.content.Context
import com.riyadm.wakenudge.core.TimeSource
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules
import com.riyadm.wakenudge.domain.repository.DiagnosticsLog
import com.riyadm.wakenudge.engine.sleeptrack.ClipEncoder
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The alarm sounds the user recorded: AAC files in the app's private files ([RecordedSoundRules.DIR]), levelled on
 * save. An alarm keeps a `file://` URI to one as an ordinary custom sound, so the ring opens it like any other and falls
 * back to the built-in tone when it cannot. Every call works off the main thread and fails to a result, never to an
 * exception.
 *
 * The folder is in credential-protected storage on purpose (a voice is personal): before the first unlock after a
 * restart it cannot be read, and an alarm then rings with the built-in tone.
 */
@Singleton
class RecordedSoundStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val time: TimeSource,
    private val diagnostics: DiagnosticsLog,
) {
    sealed interface SaveResult {
        data class Saved(val uri: String, val seconds: Int) : SaveResult
        data object TooShort : SaveResult
        data object TooQuiet : SaveResult
        data object Failed : SaveResult
    }

    private val dir: File get() = File(context.filesDir, RecordedSoundRules.DIR)

    /** Judges, levels and encodes a take of mono 16-bit [pcm] at [sampleRate]. */
    suspend fun save(pcm: ShortArray, sampleRate: Int): SaveResult = withContext(Dispatchers.IO) {
        try {
            val gain = when (val verdict = RecordedSoundRules.judge(pcm, sampleRate)) {
                RecordedSoundRules.Verdict.TooShort -> return@withContext SaveResult.TooShort
                RecordedSoundRules.Verdict.TooQuiet -> return@withContext SaveResult.TooQuiet
                is RecordedSoundRules.Verdict.Ok -> verdict.gain
            }
            val levelled = RecordedSoundRules.normalise(pcm, sampleRate, gain)
            val seconds = RecordedSoundRules.wholeSeconds(levelled.size, sampleRate)
            val name = RecordedSoundRules.newName(seconds)
            val folder = dir
            if (!folder.isDirectory && !folder.mkdirs()) return@withContext SaveResult.Failed
            // Written under a name no alarm can hold, then renamed: a file cut short is never taken for a recording.
            val partial = File(folder, name.substringBeforeLast('.') + ".tmp")
            if (!ClipEncoder.encode(levelled, sampleRate, partial, bitRate = BIT_RATE, giveUpMs = ENCODE_GIVE_UP_MS)) {
                diagnostics.warn("Recording", "a recorded sound could not be encoded")
                return@withContext SaveResult.Failed
            }
            FileOutputStream(partial, true).use { it.fd.sync() }
            if (!partial.renameTo(File(folder, name))) return@withContext SaveResult.Failed.also { partial.delete() }
            SaveResult.Saved(RecordedSoundRules.uriFor(folder.absolutePath, name), seconds)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            diagnostics.warn("Recording", "a recorded sound could not be saved: ${t.javaClass.simpleName}")
            SaveResult.Failed
        }
    }

    /** Deletes a take that was never used. Only ever a file in this store's folder, whatever [uri] says. */
    suspend fun discard(uri: String?) {
        val name = RecordedSoundRules.nameOf(uri) ?: return
        withContext(Dispatchers.IO) { runCatching { File(dir, name).delete() } }
    }

    /**
     * Deletes what [RecordedSoundRules.toDelete] says can go, given the names in use now and those [dropped] since the last
     * look. Returns how many went.
     */
    suspend fun sweep(referenced: Set<String>, dropped: Set<String>): Int = withContext(Dispatchers.IO) {
        try {
            // Locked storage (before the first unlock) lists nothing, so nothing is deleted then.
            val files = dir.listFiles()?.filter { it.isFile } ?: return@withContext 0
            val stored = files.map { RecordedSoundRules.StoredFile(it.name, it.lastModified()) }
            val doomed = RecordedSoundRules.toDelete(stored, referenced, dropped, time.nowMillis()).toSet()
            files.count { it.name in doomed && it.delete() }
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            diagnostics.warn("Recording", "cleaning up recorded sounds failed: ${t.javaClass.simpleName}")
            0
        }
    }

    companion object {
        private const val FILE_SCHEME = "file://"

        /**
         * Whether the file [uri] points at is there, looked up the way the ring opens it (the path in the URI). False for
         * anything not a recording, and for a recording on locked storage. Blocking: call it off the main thread.
         */
        fun isPresent(uri: String?): Boolean {
            if (RecordedSoundRules.nameOf(uri) == null) return false
            return runCatching { File(uri!!.removePrefix(FILE_SCHEME)).isFile }.getOrDefault(false)
        }

        /** About 240 kB for 30 seconds: clear for a voice, small on disk. */
        private const val BIT_RATE = 64_000

        /** Thirty seconds encode in well under a second on a phone; this only stops a stalled encoder. */
        private const val ENCODE_GIVE_UP_MS = 20_000L
    }
}
