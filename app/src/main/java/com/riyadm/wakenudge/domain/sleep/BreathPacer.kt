package com.riyadm.wakenudge.domain.sleep

import kotlin.math.roundToLong

/** One part of a breath. The circle is small before [IN] and after [OUT]; both holds read "Hold". */
enum class BreathPhase(val word: Word) {
    IN(Word.IN),
    /** Holding with full lungs: the circle stays big. */
    HOLD_IN(Word.HOLD),
    OUT(Word.OUT),
    /** Holding with empty lungs: the circle stays small. */
    HOLD_OUT(Word.HOLD),
    ;

    enum class Word { IN, HOLD, OUT }
}

/** The rhythms on offer. Each is one breath, repeated. */
enum class BreathRhythm(vararg steps: Step) {
    /** 4 in, 6 out: a longer out-breath, no holding. */
    SLOW(Step(BreathPhase.IN, 4_000), Step(BreathPhase.OUT, 6_000)),
    BOX(Step(BreathPhase.IN, 4_000), Step(BreathPhase.HOLD_IN, 4_000), Step(BreathPhase.OUT, 4_000), Step(BreathPhase.HOLD_OUT, 4_000)),
    FOUR_SEVEN_EIGHT(Step(BreathPhase.IN, 4_000), Step(BreathPhase.HOLD_IN, 7_000), Step(BreathPhase.OUT, 8_000)),
    ;

    val steps: List<Step> = steps.toList()
    val cycleMs: Long = this.steps.sumOf { it.ms }

    data class Step(val phase: BreathPhase, val ms: Long)

    companion object {
        val DEFAULT = SLOW
    }
}

enum class BreathLength(val minutes: Int) {
    ONE(1), THREE(3), FIVE(5);

    companion object {
        val DEFAULT = THREE
    }
}

/** Where a breathing session is at a moment. */
data class Beat(
    val phase: BreathPhase,
    /** Index of [phase] within the rhythm's breath. */
    val step: Int,
    /** Which breath, from 0. */
    val cycle: Int,
    val phaseElapsedMs: Long,
    val phaseMs: Long,
) {
    /** Whole seconds left in this phase, counting down to 1: what the text countdown shows. */
    val secondsLeft: Int get() = ((phaseMs - phaseElapsedMs + 999) / 1000).toInt()

    /** The circle, from 0 (small) to 1 (big): grows on the way in, shrinks on the way out, still on a hold. */
    val size: Float get() {
        val t = if (phaseMs <= 0) 1f else (phaseElapsedMs.toFloat() / phaseMs).coerceIn(0f, 1f)
        return when (phase) {
            BreathPhase.IN -> t
            BreathPhase.HOLD_IN -> 1f
            BreathPhase.OUT -> 1f - t
            BreathPhase.HOLD_OUT -> 0f
        }
    }

    /** Changes exactly when the phase does, even between two phases of the same kind. */
    val key: Long get() = cycle.toLong() * 16 + step
}

/**
 * The breathing pacer: pure arithmetic on the time since the session started, so a slow frame or a rotation cannot put
 * it out of step. A session is whole breaths, the number closest to the chosen length, so it always ends after an
 * out-breath (or the hold after it).
 */
object BreathPacer {
    fun phaseAt(elapsedMs: Long, rhythm: BreathRhythm): Beat {
        val at = elapsedMs.coerceAtLeast(0)
        val cycle = (at / rhythm.cycleMs).toInt()
        var inCycle = at % rhythm.cycleMs
        rhythm.steps.forEachIndexed { i, step ->
            if (inCycle < step.ms) return Beat(step.phase, i, cycle, inCycle, step.ms)
            inCycle -= step.ms
        }
        // Not reached: inCycle < cycleMs, the sum of the steps.
        val last = rhythm.steps.last()
        return Beat(last.phase, rhythm.steps.size - 1, cycle, last.ms, last.ms)
    }

    fun cycles(rhythm: BreathRhythm, length: BreathLength): Int =
        (length.minutes * 60_000.0 / rhythm.cycleMs).roundToLong().toInt().coerceAtLeast(1)

    fun totalMs(rhythm: BreathRhythm, length: BreathLength): Long = cycles(rhythm, length) * rhythm.cycleMs

    fun isDone(elapsedMs: Long, rhythm: BreathRhythm, length: BreathLength): Boolean = elapsedMs >= totalMs(rhythm, length)

    fun secondsLeftInSession(elapsedMs: Long, rhythm: BreathRhythm, length: BreathLength): Int =
        ((totalMs(rhythm, length) - elapsedMs).coerceAtLeast(0) + 999).div(1000).toInt()
}
