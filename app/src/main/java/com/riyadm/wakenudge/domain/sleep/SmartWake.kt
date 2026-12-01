package com.riyadm.wakenudge.domain.sleep

import com.riyadm.wakenudge.domain.sleep.SleepStageEstimator.Motion

/**
 * Smart wake: while a night is tracked, the next alarm may ring up to [windowMinutes] before its time, at the first moment
 * the sleeper stirs. Waking from a moment of movement is usually easier than waking from a long still stretch. It is the
 * same movement rule of thumb as the night's estimate, not a measurement of sleep stages, and the alarm's own time stays
 * the latest it can ring: the real trigger is never moved, it only fires sooner.
 *
 * The alarm is brought forward only when all of these hold:
 * 1. the window is on and the alarm is due within it (not past it, not further away);
 * 2. the sleeper has slept tonight: the estimate has found sleep onset ([SleepStageEstimator]'s ten calm minutes), so
 *    the restlessness of falling asleep or of lying awake never counts;
 * 3. they stir now: in the last minute ([RESTLESS_EPOCHS] epochs) at least one restless epoch, or in the last two
 *    minutes ([TWITCH_EPOCHS] epochs) at least [TWITCHES] twitches, judged against the night's own noise floor;
 * 4. the newest epoch carries readings, so a sensor that went quiet never decides anything.
 */
object SmartWake {
    /** The choices offered, in minutes; 0 is off. */
    val WINDOWS = listOf(0, 10, 20, 30)
    const val MAX_WINDOW_MINUTES = 30

    const val RESTLESS_EPOCHS = 2
    const val TWITCH_EPOCHS = 4
    const val TWITCHES = 2

    fun inWindow(nowMs: Long, alarmAtMs: Long, windowMinutes: Int): Boolean {
        if (windowMinutes <= 0) return false
        val ahead = alarmAtMs - nowMs
        return ahead > 0 && ahead <= windowMinutes.coerceAtMost(MAX_WINDOW_MINUTES) * 60_000L
    }

    /** Whether the sleeper is stirring now, after having slept. [epochs] are tonight's so far, in any order, with gaps. */
    fun stirring(epochs: List<Epoch>): Boolean {
        if (epochs.isEmpty()) return false
        val count = epochs.maxOf { it.index } + 1
        val byIndex = arrayOfNulls<Epoch>(count)
        epochs.forEach { if (it.index in 0 until count && it.hasMovementData) byIndex[it.index] = it }
        if (byIndex[count - 1] == null) return false
        val summary = SleepStageEstimator.estimate(epochs, count * SleepLimits.EPOCH_MS)
        val onset = summary.latencyMs?.let { (it / SleepLimits.EPOCH_MS).toInt() } ?: return false
        val motion = SleepStageEstimator.motions(byIndex)
        // The ten calm minutes that make the onset must be over before the stirring that counts.
        val firstCounted = onset + SleepStageEstimator.ONSET_EPOCHS
        fun last(n: Int) = (count - n until count).filter { it >= firstCounted }.map { motion[it] }
        val restless = last(RESTLESS_EPOCHS).any { it == Motion.RESTLESS }
        val twitches = last(TWITCH_EPOCHS).count { it == Motion.TWITCH || it == Motion.RESTLESS } >= TWITCHES
        return restless || twitches
    }

    fun shouldWake(nowMs: Long, alarmAtMs: Long, windowMinutes: Int, epochs: List<Epoch>): Boolean =
        inWindow(nowMs, alarmAtMs, windowMinutes) && stirring(epochs)
}
