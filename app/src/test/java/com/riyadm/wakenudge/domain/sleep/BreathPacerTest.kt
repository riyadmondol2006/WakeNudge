package com.riyadm.wakenudge.domain.sleep

import com.riyadm.wakenudge.domain.sleep.BreathPhase.HOLD_IN
import com.riyadm.wakenudge.domain.sleep.BreathPhase.HOLD_OUT
import com.riyadm.wakenudge.domain.sleep.BreathPhase.IN
import com.riyadm.wakenudge.domain.sleep.BreathPhase.OUT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class BreathPacerTest {
    private fun phases(rhythm: BreathRhythm, vararg at: Long) = at.map { BreathPacer.phaseAt(it, rhythm).phase }

    @Test fun `slow is 4 in and 6 out`() {
        assertEquals(listOf(IN, IN, OUT, OUT, IN), phases(BreathRhythm.SLOW, 0, 3_999, 4_000, 9_999, 10_000))
        assertEquals(10_000L, BreathRhythm.SLOW.cycleMs)
    }

    @Test fun `box is 4 in, 4 hold, 4 out, 4 hold`() {
        assertEquals(
            listOf(IN, HOLD_IN, OUT, HOLD_OUT, IN),
            phases(BreathRhythm.BOX, 0, 4_000, 8_000, 12_000, 16_000),
        )
        assertEquals(16_000L, BreathRhythm.BOX.cycleMs)
    }

    @Test fun `4-7-8 is 4 in, 7 hold, 8 out`() {
        assertEquals(
            listOf(IN, HOLD_IN, HOLD_IN, OUT, OUT, IN),
            phases(BreathRhythm.FOUR_SEVEN_EIGHT, 0, 4_000, 10_999, 11_000, 18_999, 19_000),
        )
        assertEquals(19_000L, BreathRhythm.FOUR_SEVEN_EIGHT.cycleMs)
    }

    @Test fun `slow is the default`() {
        assertEquals(BreathRhythm.SLOW, BreathRhythm.DEFAULT)
        assertEquals(BreathLength.THREE, BreathLength.DEFAULT)
    }

    @Test fun `both holds read Hold`() {
        assertEquals(setOf(BreathPhase.Word.IN, BreathPhase.Word.HOLD, BreathPhase.Word.OUT), BreathPhase.entries.map { it.word }.toSet())
        assertEquals(BreathPhase.Word.HOLD, HOLD_IN.word)
        assertEquals(BreathPhase.Word.HOLD, HOLD_OUT.word)
    }

    @Test fun `the beat counts cycles and steps`() {
        val beat = BreathPacer.phaseAt(2 * 16_000L + 9_000, BreathRhythm.BOX)
        assertEquals(2, beat.cycle)
        assertEquals(2, beat.step)
        assertEquals(OUT, beat.phase)
        assertEquals(1_000L, beat.phaseElapsedMs)
        assertEquals(4_000L, beat.phaseMs)
    }

    @Test fun `seconds left count down from the phase length to 1`() {
        assertEquals(4, BreathPacer.phaseAt(0, BreathRhythm.SLOW).secondsLeft)
        assertEquals(4, BreathPacer.phaseAt(999, BreathRhythm.SLOW).secondsLeft)
        assertEquals(3, BreathPacer.phaseAt(1_000, BreathRhythm.SLOW).secondsLeft)
        assertEquals(1, BreathPacer.phaseAt(3_999, BreathRhythm.SLOW).secondsLeft)
        assertEquals(6, BreathPacer.phaseAt(4_000, BreathRhythm.SLOW).secondsLeft)
        assertEquals(7, BreathPacer.phaseAt(4_000, BreathRhythm.FOUR_SEVEN_EIGHT).secondsLeft)
    }

    @Test fun `the circle grows on the way in, stays big on hold, shrinks on the way out, stays small on the second hold`() {
        fun size(at: Long, r: BreathRhythm = BreathRhythm.BOX) = BreathPacer.phaseAt(at, r).size
        assertEquals(0f, size(0), 0.001f)
        assertEquals(0.5f, size(2_000), 0.001f)
        assertEquals(1f, size(4_000), 0.001f)
        assertEquals(1f, size(7_999), 0.001f)
        assertEquals(0.5f, size(10_000), 0.001f)
        assertEquals(0f, size(12_000), 0.001f)
        assertEquals(0f, size(15_999), 0.001f)
        // Slow has no holds: straight from full back to empty.
        assertEquals(1f, size(4_000, BreathRhythm.SLOW), 0.001f)
        assertEquals(0.5f, size(7_000, BreathRhythm.SLOW), 0.001f)
    }

    @Test fun `time before the start reads as the start`() {
        val beat = BreathPacer.phaseAt(-5_000, BreathRhythm.SLOW)
        assertEquals(IN, beat.phase)
        assertEquals(0, beat.cycle)
        assertEquals(0L, beat.phaseElapsedMs)
    }

    @Test fun `a session is whole breaths, as close to its length as they come`() {
        val expected = mapOf(
            (BreathRhythm.SLOW to BreathLength.ONE) to 60_000L,
            (BreathRhythm.SLOW to BreathLength.THREE) to 180_000L,
            (BreathRhythm.SLOW to BreathLength.FIVE) to 300_000L,
            (BreathRhythm.BOX to BreathLength.ONE) to 64_000L, // 4 cycles
            (BreathRhythm.BOX to BreathLength.THREE) to 176_000L, // 11
            (BreathRhythm.BOX to BreathLength.FIVE) to 304_000L, // 19
            (BreathRhythm.FOUR_SEVEN_EIGHT to BreathLength.ONE) to 57_000L, // 3
            (BreathRhythm.FOUR_SEVEN_EIGHT to BreathLength.THREE) to 171_000L, // 9
            (BreathRhythm.FOUR_SEVEN_EIGHT to BreathLength.FIVE) to 304_000L, // 16
        )
        for ((key, total) in expected) {
            val (rhythm, length) = key
            assertEquals("$rhythm $length", total, BreathPacer.totalMs(rhythm, length))
            assertEquals(0L, total % rhythm.cycleMs)
            assertTrue("$rhythm $length is within half a breath of its length", abs(total - length.minutes * 60_000L) <= rhythm.cycleMs / 2)
        }
    }

    @Test fun `a session ends after the last step of a breath, never in the middle of one`() {
        for (rhythm in BreathRhythm.entries) for (length in BreathLength.entries) {
            val total = BreathPacer.totalMs(rhythm, length)
            assertFalse(BreathPacer.isDone(total - 1, rhythm, length))
            assertTrue(BreathPacer.isDone(total, rhythm, length))
            assertTrue(BreathPacer.isDone(total + 60_000, rhythm, length))
            val last = BreathPacer.phaseAt(total - 1, rhythm)
            assertEquals("$rhythm ends on its last step", rhythm.steps.size - 1, last.step)
            assertEquals(rhythm.steps.last().phase, last.phase)
        }
    }

    @Test fun `seconds left in the session round up`() {
        assertEquals(60, BreathPacer.secondsLeftInSession(0, BreathRhythm.SLOW, BreathLength.ONE))
        assertEquals(1, BreathPacer.secondsLeftInSession(59_001, BreathRhythm.SLOW, BreathLength.ONE))
        assertEquals(0, BreathPacer.secondsLeftInSession(60_000, BreathRhythm.SLOW, BreathLength.ONE))
        assertEquals(0, BreathPacer.secondsLeftInSession(90_000, BreathRhythm.SLOW, BreathLength.ONE))
    }

    @Test fun `every step change is a new key, so one vibration per change`() {
        val total = BreathPacer.totalMs(BreathRhythm.BOX, BreathLength.ONE)
        val keys = (0 until total step 250).map { BreathPacer.phaseAt(it, BreathRhythm.BOX).key }
        val changes = keys.zipWithNext().count { (a, b) -> a != b }
        // 4 cycles of 4 steps is 16 steps: 15 changes inside the session.
        assertEquals(15, changes)
    }
}
