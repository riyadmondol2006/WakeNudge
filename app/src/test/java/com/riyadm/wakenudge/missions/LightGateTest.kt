package com.riyadm.wakenudge.missions

import com.riyadm.wakenudge.domain.model.Difficulty
import com.riyadm.wakenudge.missions.light.LightGate
import com.riyadm.wakenudge.missions.light.LightGate.Phase
import com.riyadm.wakenudge.missions.light.LightGoal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Turn on the light": what counts as bright, for how long, and when the light sensor counts as dead. */
class LightGateTest {
    private val medium = LightGoal.forDifficulty(Difficulty.MEDIUM)

    /** A clock that ticks the gate every [stepMs], feeding [lux] each tick when it is not null (a sensor that keeps talking). */
    private class Run(val gate: LightGate, var now: Long = 0) {
        fun reading(lux: Float) = gate.onReading(lux)
        fun advance(ms: Long, stepMs: Long = 100, lux: Float? = null) {
            val end = now + ms
            while (now < end) {
                now += stepMs
                lux?.let { gate.onReading(it) }
                gate.tick(now)
            }
        }
    }

    private fun started(goal: LightGoal = medium, baseline: Float): Run {
        val run = Run(LightGate(goal))
        run.gate.tick(0)
        run.reading(baseline)
        run.advance(LightGate.BASELINE_MS, lux = baseline)
        return run
    }

    @Test fun `harder levels ask for more light for longer, and every level is within what a room light gives`() {
        val goals = Difficulty.entries.map(LightGoal::forDifficulty)
        assertEquals(goals.sortedBy { it.minLux }, goals)
        assertEquals(goals.sortedBy { it.holdMs }, goals)
        assertEquals(goals.sortedBy { it.capLux }, goals)
        for (g in goals) {
            assertTrue("$g: a dark bedroom (under 10 lux) never passes", g.minLux > 10f)
            assertTrue("$g: one ordinary room light (100 lux and up near it) is enough with a dark start", g.minLux <= 150f)
            assertTrue("$g: a few seconds, not a wait", g.holdMs in 2_000L..5_000L)
            assertTrue("$g: the cap is above the floor", g.capLux > g.minLux)
            assertTrue("$g: the cap is reachable by holding the phone near a lamp", g.capLux <= 600f)
        }
    }

    @Test fun `from a dark room the target is the level's floor`() {
        assertEquals(medium.minLux, medium.targetFor(0f), 0.001f)
        assertEquals(medium.minLux, medium.targetFor(5f), 0.001f)
    }

    @Test fun `a room that is already lit must get clearly brighter, but never beyond the cap`() {
        assertEquals(240f, medium.targetFor(120f), 0.001f)
        assertEquals(medium.capLux, medium.targetFor(300f), 0.001f)
        assertEquals("a genuinely bright room passes at the cap", medium.capLux, medium.targetFor(5_000f), 0.001f)
    }

    @Test fun `nothing is judged until the opening light has been measured`() {
        val run = Run(LightGate(medium))
        run.gate.tick(0)
        assertEquals(Phase.WAITING, run.gate.phase)
        run.reading(0f)
        assertEquals(Phase.MEASURING, run.gate.phase)
        assertNull(run.gate.target)
        run.advance(LightGate.BASELINE_MS - 100, lux = 0f)
        assertEquals(Phase.MEASURING, run.gate.phase)
        run.advance(200, lux = 0f)
        assertEquals(Phase.DARK, run.gate.phase)
        assertEquals(medium.minLux, run.gate.target!!, 0.001f)
    }

    @Test fun `the brightest reading of the first second is the starting point`() {
        val run = Run(LightGate(medium))
        run.gate.tick(0)
        run.reading(2f)
        run.advance(300)
        run.reading(150f) // the phone was face down and is now picked up in a lit room
        run.advance(300)
        run.reading(140f)
        run.advance(LightGate.BASELINE_MS)
        assertEquals(150f, run.gate.baseline!!, 0.001f)
        assertEquals(300f, run.gate.target!!, 0.001f)
        assertEquals("150 lux is not bright enough over a 150 lux start", Phase.DARK, run.gate.phase)
    }

    @Test fun `turning the light on and keeping it on for the hold time passes`() {
        val run = started(baseline = 1f)
        run.advance(10_000, lux = 1f)
        assertFalse(run.gate.done)
        run.advance(medium.holdMs - 200, lux = 250f)
        assertEquals(Phase.BRIGHT, run.gate.phase)
        assertFalse("not yet", run.gate.done)
        run.advance(300, lux = 250f)
        assertTrue(run.gate.done)
        assertEquals(Phase.DONE, run.gate.phase)
        assertEquals(1f, run.gate.holdProgress, 0.001f)
    }

    @Test fun `a steady lit room passes even though the sensor only reports changes`() {
        val run = started(baseline = 0f)
        run.reading(200f)
        run.advance(medium.holdMs + 100) // no further readings: the light did not change
        assertTrue(run.gate.done)
    }

    @Test fun `going dark again starts the hold over, a passing shadow does not`() {
        val run = started(baseline = 0f)
        run.reading(200f)
        run.advance(medium.holdMs / 2)
        // A hand over the sensor, but still above three quarters of the target: the hold goes on.
        run.reading(medium.minLux * 0.8f)
        run.advance(200)
        assertEquals(Phase.BRIGHT, run.gate.phase)
        assertTrue(run.gate.holdProgress > 0.4f)
        run.reading(3f)
        assertEquals(Phase.DARK, run.gate.phase)
        assertEquals(0f, run.gate.holdProgress, 0.001f)
        run.reading(medium.minLux * 0.8f)
        assertEquals("coming back needs the full target", Phase.DARK, run.gate.phase)
        run.reading(200f)
        run.advance(medium.holdMs - 300)
        assertFalse(run.gate.done)
        run.advance(400)
        assertTrue(run.gate.done)
    }

    @Test fun `time with the screen away does not count towards the hold`() {
        val run = started(baseline = 0f)
        run.reading(200f)
        run.advance(500)
        run.gate.pause()
        run.now += 60_000
        run.gate.tick(run.now)
        assertFalse(run.gate.done)
        assertTrue(run.gate.holdProgress < 0.5f)
    }

    @Test fun `a long gap between ticks counts for at most a second`() {
        val run = started(baseline = 0f)
        run.reading(200f)
        run.gate.tick(run.now + 60_000)
        assertFalse(run.gate.done)
    }

    @Test fun `a sensor that never reports is silent after a few seconds`() {
        val gate = LightGate(medium)
        var t = 0L
        while (t < LightGate.SILENT_MS - 200) { gate.tick(t); t += 100 }
        assertFalse(gate.silent)
        while (t <= LightGate.SILENT_MS + 200) { gate.tick(t); t += 100 }
        assertTrue(gate.silent)
    }

    @Test fun `a quiet sensor is asked again before it counts as silent, and an answer keeps it alive`() {
        val run = started(baseline = 0f)
        var probes = 0
        repeat(600) {
            run.now += 100
            run.gate.tick(run.now)
            if (run.gate.probeDue) {
                probes++
                run.gate.onProbe()
                run.reading(0f) // re-registering an on-change sensor gives its current value
            }
        }
        assertFalse("a minute in a dark room with a working sensor", run.gate.silent)
        assertTrue("asked about every ${LightGate.PROBE_MS} ms: $probes", probes in 20..40)
    }

    @Test fun `a sensor that stops answering mid-mission is silent`() {
        val run = started(baseline = 0f)
        repeat((LightGate.SILENT_MS / 100 + 5).toInt()) {
            run.now += 100
            run.gate.tick(run.now)
            if (run.gate.probeDue) run.gate.onProbe()
        }
        assertTrue(run.gate.silent)
    }

    @Test fun `time with the screen away does not make the sensor silent`() {
        val run = started(baseline = 0f)
        run.gate.pause()
        repeat(100) { run.now += 1_000; run.gate.pause() }
        run.gate.tick(run.now)
        assertFalse(run.gate.silent)
    }

    @Test fun `nonsense readings are ignored and do not keep a dead sensor alive`() {
        val gate = LightGate(medium)
        var t = 0L
        while (t <= LightGate.SILENT_MS + 200) {
            gate.onReading(Float.NaN)
            gate.onReading(-5f)
            gate.onReading(Float.POSITIVE_INFINITY)
            gate.tick(t)
            t += 100
        }
        assertTrue(gate.silent)
        assertEquals(Phase.WAITING, gate.phase)
    }

    @Test fun `a done gate stays done and is never silent`() {
        val run = started(baseline = 0f)
        run.reading(500f)
        run.advance(medium.holdMs + 100)
        assertTrue(run.gate.done)
        run.reading(0f)
        run.advance(LightGate.SILENT_MS * 2)
        assertTrue(run.gate.done)
        assertFalse(run.gate.silent)
    }

    @Test fun `a real change of light counts as the user doing something, sensor noise does not`() {
        val gate = LightGate(medium)
        assertTrue("the first reading", gate.onReading(0f))
        assertFalse(gate.onReading(1f))
        assertFalse(gate.onReading(2f))
        assertTrue(gate.onReading(40f))
        assertFalse(gate.onReading(42f))
        assertTrue(gate.onReading(200f))
    }

    @Test fun `screen readers hear the light in steps of ten percent of the target, not every reading`() {
        val run = started(baseline = 0f) // target 80
        run.reading(0f)
        assertEquals(0, run.gate.spokenPercent)
        run.reading(39f)
        assertEquals(40, run.gate.spokenPercent)
        run.reading(41f)
        assertEquals(50, run.gate.spokenPercent)
        run.reading(500f)
        assertEquals(100, run.gate.spokenPercent)
    }

    @Test fun `seconds left count down while bright`() {
        val run = started(baseline = 0f)
        assertEquals((medium.holdMs / 1000).toInt(), run.gate.secondsLeft)
        run.reading(200f)
        run.advance(1_100)
        assertEquals((medium.holdMs / 1000).toInt() - 1, run.gate.secondsLeft)
    }

    @Test fun `the starting point and the hold survive a rotation, and the next reading decides whether the hold goes on`() {
        val run = started(baseline = 30f)
        run.reading(200f)
        run.advance(1_000)
        val saved = run.gate.toSaved()

        val restored = LightGate.restore(medium, saved)
        assertEquals(30f, restored.baseline!!, 0.001f)
        restored.tick(0)
        restored.tick(1_000)
        assertTrue("no time counts before a reading", restored.holdProgress <= run.gate.holdProgress + 0.001f)
        restored.onReading(200f)
        restored.tick(1_100)
        assertTrue(restored.holdProgress > 0f)

        val darkAfter = LightGate.restore(medium, saved)
        darkAfter.onReading(1f)
        assertEquals(0f, darkAfter.holdProgress, 0.001f)
        assertEquals(Phase.DARK, darkAfter.phase)
    }

    @Test fun `a done gate is restored done, and a garbled save starts over`() {
        val run = started(baseline = 0f)
        run.reading(500f)
        run.advance(medium.holdMs + 100)
        assertTrue(LightGate.restore(medium, run.gate.toSaved()).done)
        val fresh = LightGate.restore(medium, listOf(1f))
        assertEquals(Phase.WAITING, fresh.phase)
        assertFalse(fresh.done)
    }
}
