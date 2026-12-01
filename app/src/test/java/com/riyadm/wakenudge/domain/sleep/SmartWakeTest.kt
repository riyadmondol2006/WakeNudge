package com.riyadm.wakenudge.domain.sleep

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Nights written one character per 30-second epoch, as in [SleepStageEstimatorTest]. */
class SmartWakeTest {
    private val min = 60_000L

    private fun night(pattern: String): List<Epoch> = pattern.mapIndexed { i, c ->
        val wobble = 1f + ((i * 7) % 5 - 2) * 0.05f
        when (c) {
            'R' -> Epoch(i, 300, 0.20f, 1.5f, 4)
            't' -> Epoch(i, 300, 0.012f * wobble, 0.12f, 1)
            '.' -> Epoch(i, 300, 0.008f * wobble, 0.03f, 0)
            '_' -> Epoch(i, 0, 0f, 0f, 0)
            else -> error("unknown epoch $c")
        }
    }

    private val fallingAsleep = "RtR".repeat(10)
    private val asleep = ".".repeat(120) + "..t...t...".repeat(6)

    @Test fun `the window is only the minutes before the alarm`() {
        val alarm = 1_000 * min
        assertTrue(SmartWake.inWindow(alarm - 20 * min, alarm, 20))
        assertTrue(SmartWake.inWindow(alarm - 1, alarm, 20))
        assertFalse("further away", SmartWake.inWindow(alarm - 20 * min - 1, alarm, 20))
        assertFalse("at the alarm time the alarm itself rings", SmartWake.inWindow(alarm, alarm, 20))
        assertFalse("after it", SmartWake.inWindow(alarm + min, alarm, 20))
        assertFalse("off", SmartWake.inWindow(alarm - min, alarm, 0))
        assertFalse("never wider than 30 minutes", SmartWake.inWindow(alarm - 45 * min, alarm, 60))
    }

    @Test fun `turning over after sleeping is stirring`() {
        assertTrue(SmartWake.stirring(night(fallingAsleep + asleep + "R")))
        assertTrue(SmartWake.stirring(night(fallingAsleep + asleep + "R.")))
    }

    @Test fun `two small movements within two minutes are stirring, one is not`() {
        assertTrue(SmartWake.stirring(night(fallingAsleep + asleep + "..t.t")))
        assertFalse(SmartWake.stirring(night(fallingAsleep + asleep + "....t")))
    }

    @Test fun `lying still is not stirring`() {
        assertFalse(SmartWake.stirring(night(fallingAsleep + asleep + "......")))
    }

    @Test fun `restlessness before sleep has started never counts`() {
        assertFalse("still falling asleep", SmartWake.stirring(night(fallingAsleep)))
        assertFalse("awake all along", SmartWake.stirring(night("RtR".repeat(80))))
        assertFalse("the calm minutes that make sleep onset are not over yet", SmartWake.stirring(night(fallingAsleep + ".".repeat(19) + "R")))
    }

    @Test fun `a sensor that went quiet decides nothing`() {
        assertFalse(SmartWake.stirring(night(fallingAsleep + asleep + "R_")))
        assertFalse(SmartWake.stirring(emptyList()))
    }

    @Test fun `it wakes only when both the window and the stirring agree`() {
        val alarm = 2_000 * min
        val stirring = night(fallingAsleep + asleep + "R")
        val still = night(fallingAsleep + asleep + "....")
        assertTrue(SmartWake.shouldWake(alarm - 10 * min, alarm, 20, stirring))
        assertFalse(SmartWake.shouldWake(alarm - 10 * min, alarm, 20, still))
        assertFalse(SmartWake.shouldWake(alarm - 25 * min, alarm, 20, stirring))
        assertFalse(SmartWake.shouldWake(alarm - 10 * min, alarm, 0, stirring))
    }
}
