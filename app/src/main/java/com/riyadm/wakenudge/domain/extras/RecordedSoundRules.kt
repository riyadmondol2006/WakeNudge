package com.riyadm.wakenudge.domain.extras

import com.riyadm.wakenudge.domain.model.SoundSettings
import com.riyadm.wakenudge.domain.model.SoundSource
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The pure rules behind an alarm sound the user records: what a recording is called and how its URI looks, whether a
 * take is good enough to wake someone, how it is levelled, when the microphone may be used, and which files can go.
 * The files themselves are handled by RecordedSoundStore, the microphone by the recorder sheet.
 *
 * A recording is an ordinary custom sound ([SoundSource.CUSTOM]) whose URI is a `file://` URI into [DIR] in the app's
 * private, credential-protected files. The ring opens it like any other custom sound; when it cannot (before the first
 * unlock, deleted, restored on another phone) the existing fallback chain plays the built-in tone.
 */
object RecordedSoundRules {
    /** Inside the app's private files; never in a backup, which carries only the URI. */
    const val DIR = "recorded_sounds"

    const val MAX_SECONDS = 30
    const val MIN_MS = 2_000

    /** Peak after levelling, a little under full scale (about -1 dBFS) so the encoder has room. */
    const val TARGET_PEAK = 29_000

    /** At most +24 dB: enough for a voice at arm's length, not so much that a quiet room's hiss becomes the alarm. */
    const val MAX_GAIN = 16.0

    /**
     * A take whose loudest 50 ms is below this (dBFS) is nearly silent. With [MAX_GAIN] anything accepted ends up with
     * its loudest moment at -16 dBFS or louder.
     */
    const val QUIET_DBFS = -40.0

    /** Cut from each end before judging and keeping: the tap on Record and on Stop. */
    const val EDGE_TRIM_MS = 150

    /** A recording no alarm has used yet is kept this long, since an open editor may be about to save it. */
    const val NEW_FILE_GRACE_MS = 24L * 60 * 60 * 1000

    private const val FRAME_MS = 50
    private const val METER_FLOOR_DBFS = -60.0
    private const val EXTENSION = ".m4a"
    private const val HEX = "0123456789abcdef"
    private val NAME = Regex("^[0-9a-f]{32}_([0-9]{1,2})\\.m4a$")
    private const val FILE_SCHEME = "file://"

    data class StoredFile(val name: String, val modifiedAt: Long)

    sealed interface Verdict {
        /** Good: keep it at [gain]. */
        data class Ok(val gain: Double) : Verdict
        data object TooShort : Verdict
        data object TooQuiet : Verdict
    }

    /** Why the microphone is not available to the recorder right now. */
    enum class MicRefusal { RINGING, TRACKING }

    // ---- names and URIs -------------------------------------------------------------------------------------------

    /** A random name with its length in whole seconds, e.g. `3f…a9_12.m4a`, so the label needs no file read. */
    fun newName(seconds: Int, random: Random = Random.Default): String = buildString {
        repeat(32) { append(HEX[random.nextInt(16)]) }
        append('_').append(seconds.coerceIn(1, MAX_SECONDS)).append(EXTENSION)
    }

    fun isValidName(name: String?): Boolean = name != null && NAME.matches(name)

    /** The length a name says, or null when it is not a recording's name. */
    fun secondsOf(name: String?): Int? = name?.let { NAME.matchEntire(it) }?.groupValues?.get(1)?.toIntOrNull()

    /** The URI an alarm keeps for [name] in the folder at [dirPath] (an absolute path). */
    fun uriFor(dirPath: String, name: String): String = FILE_SCHEME + dirPath.trimEnd('/') + "/" + name

    /**
     * The recording's name when [uri] is one of ours: a `file://` URI whose last folder is [DIR] and whose name this app
     * makes. Anything else (a song from the phone, a ringtone, a path that climbs out with `..`) is not a recording.
     */
    fun nameOf(uri: String?): String? {
        if (uri == null || !uri.startsWith(FILE_SCHEME)) return null
        val segments = uri.removePrefix(FILE_SCHEME).split('/')
        if (segments.size < 2 || segments.any { it == ".." || it == "." }) return null
        val name = segments.last()
        return name.takeIf { segments[segments.size - 2] == DIR && isValidName(it) }
    }

    fun isRecording(uri: String?): Boolean = nameOf(uri) != null

    // ---- the quality gate -----------------------------------------------------------------------------------------

    /**
     * Whether a take of [pcm] (mono 16-bit at [sampleRate]) is worth keeping. Under [MIN_MS] is too short. Otherwise the
     * ends ([EDGE_TRIM_MS]) are left out, and a take whose loudest 50 ms is below [QUIET_DBFS] is too quiet; a good one
     * gets the gain that brings its peak to [TARGET_PEAK], at most [MAX_GAIN].
     */
    fun judge(pcm: ShortArray, sampleRate: Int): Verdict {
        if (sampleRate <= 0 || pcm.size.toLong() * 1000 < MIN_MS.toLong() * sampleRate) return Verdict.TooShort
        val trim = trimSamples(sampleRate)
        val from = trim
        val to = pcm.size - trim
        if (to <= from) return Verdict.TooShort
        if (loudestFrameDbfs(pcm, sampleRate, from, to) < QUIET_DBFS) return Verdict.TooQuiet
        var peak = 0
        for (i in from until to) peak = maxOf(peak, abs(pcm[i].toInt()))
        if (peak == 0) return Verdict.TooQuiet
        return Verdict.Ok(min(TARGET_PEAK.toDouble() / peak, MAX_GAIN))
    }

    /** The take without its ends, multiplied by [gain] and held within 16 bits (never wrapped round). */
    fun normalise(pcm: ShortArray, sampleRate: Int, gain: Double): ShortArray {
        val trim = trimSamples(sampleRate)
        val size = pcm.size - 2 * trim
        if (size <= 0) return ShortArray(0)
        return ShortArray(size) { i ->
            (pcm[i + trim] * gain).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    /** The loudest 50 ms of [pcm] between [from] and [to], as RMS in dBFS (-inf for silence). */
    fun loudestFrameDbfs(pcm: ShortArray, sampleRate: Int, from: Int = 0, to: Int = pcm.size): Double {
        val frame = maxOf(1, sampleRate * FRAME_MS / 1000)
        var loudest = 0.0
        var start = from
        while (start < to) {
            val end = minOf(start + frame, to)
            loudest = maxOf(loudest, rms(pcm, start, end))
            start = end
        }
        return dbfs(loudest)
    }

    /** The level meter's reading for the first [count] samples of [frame]: 0 at -60 dBFS or below, 1 at full scale. */
    fun meterLevel(frame: ShortArray, count: Int): Float {
        val n = count.coerceIn(0, frame.size)
        if (n == 0) return 0f
        val db = dbfs(rms(frame, 0, n))
        return ((db - METER_FLOOR_DBFS) / -METER_FLOOR_DBFS).coerceIn(0.0, 1.0).toFloat()
    }

    /** Where a take stops by itself. */
    fun maxSamples(sampleRate: Int): Int = sampleRate * MAX_SECONDS

    /** The length to show and to put in the name: whole seconds, rounded, 1 to [MAX_SECONDS]. */
    fun wholeSeconds(samples: Int, sampleRate: Int): Int =
        if (sampleRate <= 0) 1 else ((samples + sampleRate / 2) / sampleRate).coerceIn(1, MAX_SECONDS)

    private fun trimSamples(sampleRate: Int) = sampleRate * EDGE_TRIM_MS / 1000

    private fun rms(pcm: ShortArray, from: Int, to: Int): Double {
        if (to <= from) return 0.0
        var sum = 0.0
        for (i in from until to) {
            val v = pcm[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / (to - from))
    }

    private fun dbfs(rms: Double): Double = if (rms <= 0.0) Double.NEGATIVE_INFINITY else 20 * log10(rms / Short.MAX_VALUE)

    // ---- the microphone is shared -----------------------------------------------------------------------------------

    /**
     * The microphone belongs to the alarm's moment and to sleep tracking's snore recording first: no take starts, and a
     * running one stops, while anything rings (any ring session, the silent sunrise glow included) or tracking runs.
     */
    fun micRefusal(ringOn: Boolean, trackingOn: Boolean): MicRefusal? = when {
        ringOn -> MicRefusal.RINGING
        trackingOn -> MicRefusal.TRACKING
        else -> null
    }

    // ---- clean-up -------------------------------------------------------------------------------------------------

    /**
     * The recordings [sounds] use: the single sound unless a bundled tone is chosen (its URI is kept while another mode is
     * picked, so switching back finds it), and every playlist entry.
     */
    fun referencedNames(sounds: Iterable<SoundSettings>): Set<String> {
        val names = HashSet<String>()
        for (s in sounds) {
            if (s.source != SoundSource.BUNDLED) nameOf(s.uri)?.let(names::add)
            s.playlist.mapNotNullTo(names, ::nameOf)
        }
        return names
    }

    /**
     * Everything that must not be deleted: every alarm's sound (a duplicate or a group's alarm shares its recording), the
     * default sound for new alarms, the timer's sound, and the sound of the ring on now.
     */
    fun keepSet(
        alarmSounds: Iterable<SoundSettings>,
        defaultSound: SoundSettings?,
        timerSound: SoundSettings?,
        ringingSound: SoundSettings?,
    ): Set<String> = referencedNames(alarmSounds + listOfNotNull(defaultSound, timerSound, ringingSound))

    /** Names an earlier look found in use that this one does not: their alarm was deleted or given another sound. */
    fun dropped(before: Set<String>, now: Set<String>): Set<String> = before - now

    /**
     * Which of [files] can be deleted. Nothing in [referenced] is touched. A recording that was in use and no longer is
     * ([droppedSinceLastLook]) goes now; any other file, a half-written one included, only once it is
     * [NEW_FILE_GRACE_MS] old, so a take just made in an open editor is safe. A file dated in the future is kept.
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
