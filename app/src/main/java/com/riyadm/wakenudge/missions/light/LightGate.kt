package com.riyadm.wakenudge.missions.light

import com.riyadm.wakenudge.domain.model.Difficulty
import kotlin.math.abs
import kotlin.math.ceil

/**
 * How bright "bright" is at one level. A dark bedroom reads under 10 lux, a room with its light on reads roughly 100 to
 * 500 lux, and a phone held up to a lamp reads well over 1,000. From a dark room the level's floor [minLux] is enough; a
 * room that was already lit when the mission opened must get [RELATIVE_FACTOR] times brighter, so a lit room does not
 * pass on its own, but never more than [capLux], which a phone held towards any lamp or window reaches. The light must
 * stay at the target for [holdMs].
 */
data class LightGoal(val minLux: Float, val holdMs: Long, val capLux: Float) {
    /** The lux to reach, given what the sensor read when the mission opened. */
    fun targetFor(baseline: Float): Float = (baseline * RELATIVE_FACTOR).coerceIn(minLux, capLux)

    companion object {
        /** "Clearly brighter" than the starting light: double it. */
        const val RELATIVE_FACTOR = 2f

        fun forDifficulty(difficulty: Difficulty): LightGoal = when (difficulty) {
            // A bedside lamp is enough.
            Difficulty.EASY -> LightGoal(minLux = 30f, holdMs = 2_000, capLux = 250f)
            // A room light, or a lamp held close.
            Difficulty.MEDIUM -> LightGoal(minLux = 80f, holdMs = 3_000, capLux = 400f)
            // The main light of the room, held for longer.
            Difficulty.HARD -> LightGoal(minLux = 150f, holdMs = 5_000, capLux = 600f)
        }
    }
}

/**
 * The "Turn on the light" mission without Android: feed it every light reading ([onReading]) and call [tick] a few times a
 * second while the screen is in front, [pause] while it is not. Time comes only from [tick], with each step capped, so
 * time behind another app or with the screen off never counts.
 *
 * The light sensor reports only when the light changes, so a steady room is silent by nature. The mission therefore asks
 * again ([probeDue]: re-register the listener, which makes a working sensor report its current value) after
 * [PROBE_MS] without a reading, and counts the sensor as dead ([silent]) after [SILENT_MS].
 */
class LightGate(private val goal: LightGoal) {
    enum class Phase {
        /** No reading yet. */
        WAITING,
        /** Taking the starting light, for [BASELINE_MS] after the first reading. */
        MEASURING,
        DARK,
        BRIGHT,
        DONE,
    }

    var phase: Phase = Phase.WAITING
        private set

    /** The brightest reading of the first [BASELINE_MS]: the light the mission opened in. Null while still measuring. */
    var baseline: Float? = null
        private set

    /** The latest valid reading, or null before the first. */
    var lux: Float? = null
        private set

    private var measuringMax = 0f
    private var measuringMs = 0L
    private var brightMs = 0L
    private var bright = false

    /** After a restore the hold is only carried on once a reading says the room is still bright. */
    private var awaitingConfirm = false

    private var lastTick = -1L
    private var quietMs = 0L
    private var sinceProbeMs = 0L
    private var lastNotable: Float? = null

    val target: Float? get() = baseline?.let(goal::targetFor)
    val done: Boolean get() = phase == Phase.DONE

    /** The sensor has said nothing for [SILENT_MS] of screen-on time, even when asked again: the phone cannot do this mission. */
    val silent: Boolean get() = !done && quietMs >= SILENT_MS

    /** The sensor has been quiet for [PROBE_MS]: re-register it, then call [onProbe]. */
    val probeDue: Boolean get() = !done && sinceProbeMs >= PROBE_MS

    /** How much of the hold is done, 0 to 1. */
    val holdProgress: Float get() = if (done) 1f else (brightMs.toFloat() / goal.holdMs).coerceIn(0f, 1f)

    /** Whole seconds of hold still needed. */
    val secondsLeft: Int get() = ceil((goal.holdMs - brightMs).coerceAtLeast(0) / 1_000.0).toInt()

    /** The light as a share of the target in steps of ten percent, for a screen reader: it changes far less often than the reading. */
    val spokenPercent: Int
        get() {
            val t = target ?: return 0
            val l = lux ?: return 0
            return ((l / t * 10).toInt() * 10).coerceIn(0, 100)
        }

    /** Light as a share of the target, 0 to 1, for the meter. */
    val meter: Float
        get() {
            val t = target ?: return 0f
            return ((lux ?: 0f) / t).coerceIn(0f, 1f)
        }

    /**
     * A reading from the light sensor. Nonsense (negative, not a number, infinite) is ignored. Returns whether the light
     * changed enough to show someone is doing something (a lamp, a curtain), rather than sensor noise.
     */
    fun onReading(value: Float): Boolean {
        if (value.isNaN() || value.isInfinite() || value < 0f) return false
        val reading = value.coerceAtMost(MAX_LUX)
        quietMs = 0
        sinceProbeMs = 0
        lux = reading
        val previous = lastNotable
        val notable = previous == null || abs(reading - previous) >= NOTABLE_LUX && abs(reading - previous) >= previous * NOTABLE_SHARE
        if (notable) lastNotable = reading
        when (phase) {
            Phase.WAITING -> {
                phase = Phase.MEASURING
                measuringMax = reading
                measuringMs = 0
            }
            Phase.MEASURING -> measuringMax = maxOf(measuringMax, reading)
            Phase.DARK, Phase.BRIGHT -> judge(reading)
            Phase.DONE -> Unit
        }
        return notable
    }

    private fun judge(reading: Float) {
        val t = target ?: return
        awaitingConfirm = false
        // Coming into the light needs the full target; a passing shadow while bright does not end the hold.
        bright = reading >= if (bright) t * STAY_BRIGHT_SHARE else t
        if (!bright) brightMs = 0
        phase = if (bright) Phase.BRIGHT else Phase.DARK
    }

    /** About every 100 to 250 ms while the mission is on screen. */
    fun tick(now: Long) {
        val step = if (lastTick < 0) 0L else (now - lastTick).coerceIn(0, MAX_STEP_MS)
        lastTick = now
        if (done) return
        quietMs += step
        sinceProbeMs += step
        when (phase) {
            Phase.MEASURING -> {
                measuringMs += step
                if (measuringMs >= BASELINE_MS) {
                    baseline = measuringMax
                    phase = Phase.DARK
                    bright = false
                    lux?.let(::judge)
                }
            }
            Phase.BRIGHT -> if (bright && !awaitingConfirm) {
                brightMs += step
                if (brightMs >= goal.holdMs) phase = Phase.DONE
            }
            else -> Unit
        }
    }

    /** The mission is not in front (another app, screen off): the time until the next [tick] does not count. */
    fun pause() {
        lastTick = -1
    }

    /** The listener was registered again. */
    fun onProbe() {
        sinceProbeMs = 0
    }

    /** What survives a rotation: the starting light, the hold so far, and whether it is done. */
    fun toSaved(): List<Float> = listOf(baseline ?: Float.NaN, brightMs.toFloat(), if (done) 1f else 0f)

    companion object {
        /** How long the opening light is measured. */
        const val BASELINE_MS = 1_000L

        /** Quiet time after which the sensor is asked again. */
        const val PROBE_MS = 2_000L

        /** Quiet time, asked again twice, after which the sensor counts as dead. */
        const val SILENT_MS = 6_000L

        /** While bright, the light may dip to this share of the target (a hand, a shadow) without ending the hold. */
        const val STAY_BRIGHT_SHARE = 0.75f

        /** A change of light of at least this many lux and this share counts as the user doing something. */
        private const val NOTABLE_LUX = 5f
        private const val NOTABLE_SHARE = 0.2f

        /** Well above direct sunlight; anything more is a broken reading. */
        private const val MAX_LUX = 200_000f
        private const val MAX_STEP_MS = 1_000L

        fun restore(goal: LightGoal, saved: List<Float>): LightGate {
            val gate = LightGate(goal)
            if (saved.size != 3) return gate
            val (baseline, brightMs, done) = saved
            if (baseline.isNaN() || baseline < 0f) return gate
            gate.baseline = baseline
            gate.phase = Phase.DARK
            if (done == 1f) {
                gate.phase = Phase.DONE
                return gate
            }
            if (brightMs > 0f && brightMs < goal.holdMs) {
                gate.brightMs = brightMs.toLong()
                gate.bright = true
                gate.awaitingConfirm = true
                gate.phase = Phase.BRIGHT
            }
            return gate
        }
    }
}
