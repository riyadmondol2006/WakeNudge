package com.riyadm.wakenudge.domain.extras

import com.riyadm.wakenudge.domain.extras.RecordedSoundRules.MicRefusal
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules.StoredFile
import com.riyadm.wakenudge.domain.extras.RecordedSoundRules.Verdict
import com.riyadm.wakenudge.domain.model.SoundMode
import com.riyadm.wakenudge.domain.model.SoundSettings
import com.riyadm.wakenudge.domain.model.SoundSource
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordedSoundRulesTest {

    private val rate = 44_100
    private val dir = "/data/user/0/com.riyadm.wakenudge/files/recorded_sounds"

    /** A [seconds]-long 440 Hz tone at [amplitude] (0..1 of full scale), with silence for the first and last 0.2 s. */
    private fun voice(seconds: Double, amplitude: Double): ShortArray {
        val n = (seconds * rate).roundToInt()
        val edge = (0.2 * rate).toInt()
        return ShortArray(n) { i ->
            if (i < edge || i >= n - edge) 0 else (sin(2 * PI * 440 * i / rate) * amplitude * Short.MAX_VALUE).roundToInt().toShort()
        }
    }

    private fun noise(seconds: Double, amplitude: Double, seed: Int = 7): ShortArray {
        val r = Random(seed)
        return ShortArray((seconds * rate).roundToInt()) { ((r.nextDouble() * 2 - 1) * amplitude * Short.MAX_VALUE).roundToInt().toShort() }
    }

    // ---- names and URIs -------------------------------------------------------------------------------------------

    @Test fun `a new recording's name is random, carries its length and is always allowed`() {
        val random = Random(42)
        val names = (1..500).map { RecordedSoundRules.newName(12, random) }
        names.forEach { assertTrue(it, RecordedSoundRules.isValidName(it)) }
        assertEquals(names.size, names.toSet().size)
        names.forEach { assertEquals(12, RecordedSoundRules.secondsOf(it)) }
        assertNotEquals(RecordedSoundRules.newName(3, Random(1)), RecordedSoundRules.newName(3, Random(2)))
    }

    @Test fun `the length in a name is kept between 1 and 30 seconds`() {
        assertEquals(1, RecordedSoundRules.secondsOf(RecordedSoundRules.newName(0)))
        assertEquals(30, RecordedSoundRules.secondsOf(RecordedSoundRules.newName(99)))
    }

    @Test fun `only names this app makes are allowed`() {
        val ok = "0123456789abcdef0123456789abcdef_12.m4a"
        assertTrue(RecordedSoundRules.isValidName(ok))
        for (bad in listOf(
            null, "", "x.m4a", "../0123456789abcdef0123456789abcdef_12.m4a", "0123456789abcdef0123456789abcdef_12.tmp",
            "0123456789ABCDEF0123456789ABCDEF_12.m4a", "0123456789abcdef0123456789abcdef_123.m4a",
            "0123456789abcdef0123456789abcdef.m4a", "0123456789abcdef0123456789abcdef_12.m4a/x",
        )) assertFalse("$bad", RecordedSoundRules.isValidName(bad))
    }

    @Test fun `a recording's URI is a file in the recordings folder, and only such a URI names a recording`() {
        val name = RecordedSoundRules.newName(5, Random(3))
        val uri = RecordedSoundRules.uriFor(dir, name)
        assertEquals("file://$dir/$name", uri)
        assertEquals(name, RecordedSoundRules.nameOf(uri))
        assertTrue(RecordedSoundRules.isRecording(uri))
        // A trailing slash on the folder does not double it.
        assertEquals("file://$dir/$name", RecordedSoundRules.uriFor("$dir/", name))
        for (other in listOf(
            null, "", "content://com.android.providers.media.documents/document/audio%3A42",
            "file:///sdcard/Music/$name", "file://$dir/../$name", "file://$dir/notes.txt", "content://x/recorded_sounds/$name",
            "android.resource://com.riyadm.wakenudge/123", "$dir/$name",
        )) assertNull("$other", RecordedSoundRules.nameOf(other))
    }

    // ---- the quality gate -----------------------------------------------------------------------------------------

    @Test fun `a clear take of two seconds or more is accepted and raised to just under full scale`() {
        val take = voice(3.0, 0.1)
        val verdict = RecordedSoundRules.judge(take, rate)
        assertTrue(verdict is Verdict.Ok)
        val out = RecordedSoundRules.normalise(take, rate, (verdict as Verdict.Ok).gain)
        val peak = out.maxOf { abs(it.toInt()) }
        assertTrue("peak $peak", peak in 28_500..RecordedSoundRules.TARGET_PEAK)
    }

    @Test fun `normalising trims the taps of Record and Stop and keeps the length otherwise`() {
        val take = voice(3.0, 0.5)
        val gain = (RecordedSoundRules.judge(take, rate) as Verdict.Ok).gain
        val out = RecordedSoundRules.normalise(take, rate, gain)
        val trim = rate * RecordedSoundRules.EDGE_TRIM_MS / 1000
        assertEquals(take.size - 2 * trim, out.size)
    }

    @Test fun `a click when Record is tapped neither sets the level nor passes for sound`() {
        val take = noise(4.0, 0.0005)
        // A full-scale tap in the first 50 ms, and another as Stop is tapped.
        for (i in 0 until 2_000) take[i] = if (i % 2 == 0) Short.MAX_VALUE else Short.MIN_VALUE
        for (i in take.size - 2_000 until take.size) take[i] = Short.MAX_VALUE
        assertEquals(Verdict.TooQuiet, RecordedSoundRules.judge(take, rate))
    }

    @Test fun `a loud take is brought down to the target, never left clipping`() {
        val take = voice(3.0, 1.0)
        val gain = (RecordedSoundRules.judge(take, rate) as Verdict.Ok).gain
        assertTrue(gain <= 1.0)
        val out = RecordedSoundRules.normalise(take, rate, gain)
        assertTrue(out.maxOf { abs(it.toInt()) } <= RecordedSoundRules.TARGET_PEAK)
    }

    @Test fun `the gain is capped, and whatever passes ends up loud`() {
        // Just above the quiet line: the cap is reached, and the loudest moment still ends up well above it.
        val take = voice(3.0, 0.02)
        val gain = (RecordedSoundRules.judge(take, rate) as Verdict.Ok).gain
        assertTrue(gain <= RecordedSoundRules.MAX_GAIN)
        val out = RecordedSoundRules.normalise(take, rate, gain)
        assertTrue(RecordedSoundRules.loudestFrameDbfs(out, rate) >= -20.0)
    }

    @Test fun `nothing but a quiet room is too quiet`() {
        assertEquals(Verdict.TooQuiet, RecordedSoundRules.judge(noise(5.0, 0.003), rate))
        assertEquals(Verdict.TooQuiet, RecordedSoundRules.judge(ShortArray(rate * 5), rate))
        assertEquals(Verdict.TooQuiet, RecordedSoundRules.judge(voice(5.0, 0.005), rate))
    }

    @Test fun `under two seconds is too short, whatever its level`() {
        assertEquals(Verdict.TooShort, RecordedSoundRules.judge(voice(1.9, 0.5), rate))
        assertEquals(Verdict.TooShort, RecordedSoundRules.judge(ShortArray(0), rate))
        assertTrue(RecordedSoundRules.judge(voice(2.0, 0.5), rate) is Verdict.Ok)
    }

    @Test fun `a broken sample rate is refused rather than guessed`() {
        assertEquals(Verdict.TooShort, RecordedSoundRules.judge(voice(3.0, 0.5), 0))
    }

    @Test fun `normalising never wraps around`() {
        val take = ShortArray(rate * 3) { if (it % 2 == 0) 20_000 else -20_000 }
        val out = RecordedSoundRules.normalise(take, rate, 30.0)
        assertTrue(out.all { it == Short.MAX_VALUE || it == Short.MIN_VALUE })
    }

    @Test fun `the level meter runs from silence to full scale`() {
        assertEquals(0f, RecordedSoundRules.meterLevel(ShortArray(800), 800), 0f)
        assertEquals(1f, RecordedSoundRules.meterLevel(ShortArray(800) { Short.MAX_VALUE }, 800), 0.01f)
        val mid = RecordedSoundRules.meterLevel(ShortArray(800) { 1_000 }, 800)
        assertTrue("$mid", mid in 0.3f..0.8f)
        assertEquals(0f, RecordedSoundRules.meterLevel(ShortArray(0), 0), 0f)
    }

    @Test fun `a take stops at thirty seconds`() {
        assertEquals(rate * 30, RecordedSoundRules.maxSamples(rate))
        assertEquals(12, RecordedSoundRules.wholeSeconds(rate * 12 + 100, rate))
        assertEquals(1, RecordedSoundRules.wholeSeconds(10, rate))
    }

    // ---- the microphone is shared -----------------------------------------------------------------------------------

    @Test fun `the microphone is refused while anything rings or sleep tracking runs`() {
        assertNull(RecordedSoundRules.micRefusal(ringOn = false, trackingOn = false))
        assertEquals(MicRefusal.RINGING, RecordedSoundRules.micRefusal(ringOn = true, trackingOn = false))
        assertEquals(MicRefusal.TRACKING, RecordedSoundRules.micRefusal(ringOn = false, trackingOn = true))
        // A ring is the more urgent reason.
        assertEquals(MicRefusal.RINGING, RecordedSoundRules.micRefusal(ringOn = true, trackingOn = true))
    }

    // ---- clean-up -------------------------------------------------------------------------------------------------

    private fun rec(seed: Int) = RecordedSoundRules.newName(5, Random(seed))
    private fun custom(name: String) = SoundSettings(source = SoundSource.CUSTOM, uri = RecordedSoundRules.uriFor(dir, name))

    @Test fun `every place a sound is kept counts as using its recording`() {
        val a = rec(1); val b = rec(2); val c = rec(3); val d = rec(4); val e = rec(5)
        val used = RecordedSoundRules.referencedNames(
            listOf(
                custom(a),
                // A playlist holding a recording.
                SoundSettings(mode = SoundMode.RANDOM_CUSTOM, playlist = listOf("content://x/1", RecordedSoundRules.uriFor(dir, b))),
                // The single sound is kept while another mode is picked, so switching back finds it.
                custom(c).copy(mode = SoundMode.RANDOM_BUNDLED),
                // A system ringtone and a file from the phone are not recordings.
                SoundSettings(source = SoundSource.SYSTEM, uri = "content://settings/system/alarm_alert"),
                SoundSettings(source = SoundSource.CUSTOM, uri = "content://com.android.externalstorage.documents/document/x"),
                // A bundled tone with a leftover URI does not keep it: the URI is never played.
                custom(d).copy(source = SoundSource.BUNDLED),
                SoundSettings(source = SoundSource.CUSTOM, uri = null),
            ),
        )
        assertEquals(setOf(a, b, c), used)
        assertFalse(e in used)
    }

    @Test fun `the default sound for new alarms, the timer and the ring on now keep theirs`() {
        val alarm = rec(10); val defaults = rec(11); val timer = rec(12); val ringing = rec(13); val stray = rec(14)
        val keep = RecordedSoundRules.keepSet(
            alarmSounds = listOf(custom(alarm), custom(alarm)), // a duplicated alarm or a group's copy shares it
            defaultSound = custom(defaults),
            timerSound = custom(timer),
            ringingSound = custom(ringing),
        )
        assertEquals(setOf(alarm, defaults, timer, ringing), keep)
        val files = listOf(alarm, defaults, timer, ringing, stray).map { StoredFile(it, modifiedAt = 0) }
        val day = RecordedSoundRules.NEW_FILE_GRACE_MS
        assertEquals(listOf(stray), RecordedSoundRules.toDelete(files, keep, droppedSinceLastLook = emptySet(), now = day))
        // Even named as dropped, a file still in use stays.
        assertEquals(listOf(stray), RecordedSoundRules.toDelete(files, keep, droppedSinceLastLook = setOf(alarm, defaults, stray), now = 1))
        assertEquals(setOf(alarm), RecordedSoundRules.keepSet(listOf(custom(alarm)), null, null, null))
    }

    @Test fun `a recording that was used and no longer is goes at once, a new one waits a day`() {
        val dropped = rec(20); val fresh = rec(21); val old = rec(22); val future = rec(23)
        val now = 10 * RecordedSoundRules.NEW_FILE_GRACE_MS
        val files = listOf(
            StoredFile(dropped, now - 1_000),
            StoredFile(fresh, now - RecordedSoundRules.NEW_FILE_GRACE_MS + 1),
            StoredFile(old, now - RecordedSoundRules.NEW_FILE_GRACE_MS),
            // The clock was moved back: kept.
            StoredFile(future, now + 60_000),
            // A half-written take is cleaned up after the same day.
            StoredFile("0123456789abcdef0123456789abcdef.tmp", now - RecordedSoundRules.NEW_FILE_GRACE_MS),
            StoredFile("0123456789abcdef0123456789abcdee.tmp", now - 1),
        )
        assertEquals(
            listOf(dropped, old, "0123456789abcdef0123456789abcdef.tmp"),
            RecordedSoundRules.toDelete(files, referenced = emptySet(), droppedSinceLastLook = setOf(dropped), now = now),
        )
    }

    @Test fun `what an earlier look used that this one does not was dropped`() {
        assertEquals(setOf("a"), RecordedSoundRules.dropped(setOf("a", "b"), setOf("b", "c")))
        assertEquals(emptySet<String>(), RecordedSoundRules.dropped(emptySet(), setOf("b")))
    }
}
