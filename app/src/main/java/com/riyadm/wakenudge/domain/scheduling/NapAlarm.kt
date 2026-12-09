package com.riyadm.wakenudge.domain.scheduling

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.model.AlarmDefaults
import com.riyadm.wakenudge.domain.model.Hardness
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * "Ring in 20 minutes": an ordinary one-time alarm, pinned to its date, that deletes itself once dismissed. Pure, so the
 * list's Nap sheet, its preview ("Rings at 14:35") and the tests all agree on the minute it rings.
 */
object NapAlarm {

    /** The lengths the sheet offers, in minutes. */
    val CHOICES: List<Int> = listOf(15, 20, 30, 45, 60, 90)
    const val DEFAULT_MINUTES = 20
    const val MAX_MINUTES = 180

    /**
     * The level a nap gets: the default level, but never past Normal, so a Hard default can't edit-lock a nap for hours
     * or take away the Emergency stop of something set on a whim. A Custom default (never stored, but tolerated) is Normal.
     */
    fun levelFor(defaultLevel: Hardness): Hardness = if (defaultLevel == Hardness.EASY) Hardness.EASY else Hardness.NORMAL

    /**
     * When a nap of [minutes] started at [now] rings: [now] plus the nap, rounded up to a whole minute, so it is never
     * shorter than asked and never in the current minute.
     *
     * An alarm stores a wall-clock time, which the calculator reads at its first occurrence. In the hour a fall-back
     * repeats, some instants can't be written that way (01:10 the second time round reads as the first 01:10, already
     * gone); then the nap rings at the closest minute that can be, earlier rather than later, and later only when no
     * earlier minute is still ahead. A spring-forward gap needs nothing: an instant is never inside it.
     */
    fun ringAt(now: ZonedDateTime, minutes: Int): ZonedDateTime {
        val length = minutes.coerceIn(1, MAX_MINUTES).toLong()
        val raw = now.plusMinutes(length)
        val target = raw.truncatedTo(ChronoUnit.MINUTES).let { if (it == raw) it else it.plusMinutes(1) }
        if (storable(target)) return target
        val earliest = now.truncatedTo(ChronoUnit.MINUTES).plusMinutes(1)
        var earlier = target.minusMinutes(1)
        while (!earlier.isBefore(earliest)) {
            if (storable(earlier)) return earlier
            earlier = earlier.minusMinutes(1)
        }
        var later = target.plusMinutes(1)
        // A zone moves its clocks by at most a few hours; the bound only keeps a broken rule from looping.
        repeat(MAX_SHIFT_MINUTES) {
            if (storable(later)) return later
            later = later.plusMinutes(1)
        }
        return target
    }

    /**
     * The nap as a new alarm, from [defaults] the way the editor makes one, at [levelFor] the default level. It ignores
     * vacation mode and exception days: a nap is set for today, on purpose, and nothing may hold it back.
     */
    fun create(now: ZonedDateTime, minutes: Int, defaults: AlarmDefaults, label: String = DEFAULT_LABEL): Alarm {
        val at = ringAt(now, minutes)
        return defaults.newAlarm(
            Alarm(
                label = label,
                hour = at.hour,
                minute = at.minute,
                repeatDaysMask = 0,
                oneTimeEpochDay = at.toLocalDate().toEpochDay(),
                respectExceptions = false,
                ignoreVacation = true,
                deleteAfterUse = true,
                upcomingNoticeMinutes = 0,
            ),
            levelOverride = levelFor(defaults.level),
        )
    }

    /** Whether the calculator, reading [t]'s wall time back, lands on [t] itself. */
    private fun storable(t: ZonedDateTime): Boolean =
        ZonedDateTime.of(t.toLocalDateTime(), t.zone).toInstant() == t.toInstant()

    const val DEFAULT_LABEL = "Nap"
    private const val MAX_SHIFT_MINUTES = 6 * 60
}
