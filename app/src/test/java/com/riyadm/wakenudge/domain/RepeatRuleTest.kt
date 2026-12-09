package com.riyadm.wakenudge.domain

import com.riyadm.wakenudge.domain.model.Alarm
import com.riyadm.wakenudge.domain.scheduling.RepeatRule
import java.time.DayOfWeek
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RepeatRuleTest {
    // 2026-12-07 is a Monday.
    private val monday: LocalDate = LocalDate.of(2026, 12, 7)
    private val monWed = Alarm.maskOf(listOf(DayOfWeek.MONDAY, DayOfWeek.WEDNESDAY))

    private fun everyWeeks(n: Int, anchor: LocalDate? = monday, mask: Int = monWed) =
        Alarm(repeatDaysMask = mask, repeatEveryWeeks = n, repeatAnchorEpochDay = anchor?.toEpochDay())

    private fun cycle(on: Int, off: Int, anchor: LocalDate? = monday) =
        Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK, cycleOnDays = on, cycleOffDays = off, repeatAnchorEpochDay = anchor?.toEpochDay())

    private fun days(from: LocalDate, count: Int) = (0L until count).map { from.plusDays(it) }

    @Test fun `a new alarm repeats every week and the rule allows every day`() {
        val alarm = Alarm(repeatDaysMask = monWed)
        assertEquals(RepeatRule.Pattern.Weekly, RepeatRule.of(alarm))
        assertTrue(days(monday.minusDays(400), 800).all { RepeatRule.allows(alarm, it) })
        assertTrue(RepeatRule.isWeekly(alarm))
    }

    @Test fun `every 2 weeks rings in the anchor's 7-day block and skips the next`() {
        val alarm = everyWeeks(2)
        val allowed = days(monday, 28).filter { RepeatRule.allows(alarm, it) }.map { it.dayOfMonth }
        // Blocks: Dec 7-13 on, 14-20 off, 21-27 on, 28-Jan 3 off. The rule only says which blocks; weekdays are the mask's job.
        assertEquals((7..13).toList() + (21..27).toList(), allowed)
    }

    @Test fun `weeks are counted from the start date, not from the start of a calendar week`() {
        val thursday = LocalDate.of(2026, 12, 10)
        val alarm = everyWeeks(3, anchor = thursday)
        assertTrue(RepeatRule.allows(alarm, thursday))
        assertTrue("the block runs Thursday to Wednesday", RepeatRule.allows(alarm, thursday.plusDays(6)))
        assertFalse(RepeatRule.allows(alarm, thursday.plusDays(7)))
        assertFalse(RepeatRule.allows(alarm, thursday.plusDays(20)))
        assertTrue(RepeatRule.allows(alarm, thursday.plusDays(21)))
    }

    @Test fun `days on, days off repeats the cycle from the first day on`() {
        val alarm = cycle(on = 4, off = 4)
        val pattern = days(monday, 24).map { if (RepeatRule.allows(alarm, it)) 1 else 0 }
        assertEquals(listOf(1, 1, 1, 1, 0, 0, 0, 0).let { it + it + it }, pattern)
        val twoOnOneOff = cycle(on = 2, off = 1)
        assertEquals(listOf(1, 1, 0, 1, 1, 0), days(monday, 6).map { if (RepeatRule.allows(twoOnOneOff, it)) 1 else 0 })
    }

    @Test fun `nothing rings before the start date`() {
        assertFalse(RepeatRule.allows(everyWeeks(2), monday.minusDays(1)))
        assertFalse(RepeatRule.allows(everyWeeks(2), monday.minusDays(14)))
        assertFalse(RepeatRule.allows(cycle(3, 3), monday.minusDays(1)))
        assertFalse(RepeatRule.allows(cycle(3, 3), monday.minusDays(6)))
        assertTrue(RepeatRule.allows(cycle(3, 3), monday))
    }

    @Test fun `corrupt or missing pattern data falls back to every week, never to no ring`() {
        val corrupt = listOf(
            everyWeeks(2, anchor = null),
            everyWeeks(0),
            everyWeeks(-3),
            everyWeeks(5),
            everyWeeks(Int.MAX_VALUE),
            cycle(4, 4, anchor = null),
            cycle(0, 4),
            cycle(4, 0),
            cycle(15, 4),
            cycle(4, 15),
            cycle(-1, -1),
            cycle(Int.MIN_VALUE, 3),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = Long.MAX_VALUE),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = -1),
            Alarm(repeatDaysMask = monWed, repeatEveryWeeks = 2, repeatAnchorEpochDay = Long.MIN_VALUE),
        )
        for (alarm in corrupt) {
            assertEquals("$alarm", RepeatRule.Pattern.Weekly, RepeatRule.of(alarm))
            assertTrue("$alarm", days(monday.minusDays(30), 120).all { RepeatRule.allows(alarm, it) })
        }
    }

    @Test fun `a cycle wins over a stray week count, and a half-set cycle is plain weekly`() {
        val both = cycle(2, 2).copy(repeatEveryWeeks = 3)
        assertEquals(RepeatRule.Pattern.Cycle(2, 2, monday), RepeatRule.of(both))
        val half = everyWeeks(2).copy(cycleOnDays = 3)
        assertEquals(RepeatRule.Pattern.Weekly, RepeatRule.of(half))
    }

    @Test fun `the limits are 4 weeks and 14 days on or off`() {
        assertEquals(RepeatRule.Pattern.EveryWeeks(4, monday), RepeatRule.of(everyWeeks(4)))
        assertEquals(RepeatRule.Pattern.Cycle(14, 14, monday), RepeatRule.of(cycle(14, 14)))
        assertEquals(RepeatRule.Pattern.Cycle(1, 1, monday), RepeatRule.of(cycle(1, 1)))
    }

    @Test fun `normalized clears what does not count, so a stored pattern is always a valid one or the defaults`() {
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(everyWeeks(7)))
        assertEquals(Alarm(repeatDaysMask = monWed), RepeatRule.normalized(everyWeeks(2, anchor = null)))
        assertEquals(everyWeeks(2), RepeatRule.normalized(everyWeeks(2)))
        // A cycle needs every day: the weekday mask must never narrow it.
        assertEquals(cycle(4, 4), RepeatRule.normalized(cycle(4, 4).copy(repeatDaysMask = monWed, repeatEveryWeeks = 2)))
        assertEquals(Alarm(repeatDaysMask = Alarm.EVERY_DAY_MASK), RepeatRule.normalized(cycle(0, 3)))
        // A one-time alarm has no pattern.
        assertEquals(Alarm(), RepeatRule.normalized(everyWeeks(2, mask = 0)))
        assertEquals(Alarm(), RepeatRule.normalized(cycle(4, 4).copy(repeatDaysMask = 0)))
    }

    @Test fun `ring index counts the pattern's own rings from the start date`() {
        assertNull(RepeatRule.ringIndex(Alarm(repeatDaysMask = monWed), monday))
        val alarm = everyWeeks(2)
        val rings = days(monday, 56).filter { alarm.repeatsOn(it.dayOfWeek) && RepeatRule.allows(alarm, it) }
        assertEquals(8, rings.size)
        assertEquals((0L until 8).toList(), rings.map { RepeatRule.ringIndex(alarm, it) })

        val shifts = cycle(3, 2)
        val on = days(monday, 50).filter { RepeatRule.allows(shifts, it) }
        assertEquals((0L until on.size).toList(), on.map { RepeatRule.ringIndex(shifts, it) })
    }

    @Test fun `ring index with an anchor in the middle of the mask's week`() {
        val friday = LocalDate.of(2026, 12, 11)
        val alarm = everyWeeks(2, anchor = friday, mask = Alarm.maskOf(listOf(DayOfWeek.MONDAY, DayOfWeek.FRIDAY, DayOfWeek.SATURDAY)))
        val rings = days(friday, 70).filter { alarm.repeatsOn(it.dayOfWeek) && RepeatRule.allows(alarm, it) }
        assertEquals((0L until rings.size).toList(), rings.map { RepeatRule.ringIndex(alarm, it) })
        assertEquals(listOf(friday, friday.plusDays(1), friday.plusDays(3)), rings.take(3))
    }

    @Test fun `same pattern compares only what the schedule uses`() {
        val a = everyWeeks(2)
        assertTrue(RepeatRule.samePattern(a, a.copy(label = "x")))
        assertFalse(RepeatRule.samePattern(a, a.copy(repeatEveryWeeks = 3)))
        assertFalse(RepeatRule.samePattern(a, a.copy(repeatAnchorEpochDay = monday.plusDays(1).toEpochDay())))
        assertFalse(RepeatRule.samePattern(cycle(2, 2), cycle(2, 3)))
        assertFalse(RepeatRule.samePattern(cycle(2, 2), cycle(3, 2)))
        assertTrue(RepeatRule.samePattern(Alarm(), Alarm()))
    }

    @Test fun `the editor's choices keep a start date already set and otherwise take the given one`() {
        val tuesday = monday.plusDays(1)
        val weekly = Alarm(repeatDaysMask = monWed)
        val two = RepeatRule.everyWeeks(weekly, 2, defaultAnchor = tuesday)
        assertEquals(RepeatRule.Pattern.EveryWeeks(2, tuesday), RepeatRule.of(two))
        assertEquals(monWed, two.repeatDaysMask)
        assertEquals("switching 2 to 3 weeks keeps the start", RepeatRule.Pattern.EveryWeeks(3, tuesday), RepeatRule.of(RepeatRule.everyWeeks(two, 3, monday)))
        assertEquals("every week clears the pattern", weekly, RepeatRule.everyWeeks(two, 1, monday))

        val shifts = RepeatRule.cycle(two, on = 4, off = 3, defaultAnchor = monday)
        assertEquals(RepeatRule.Pattern.Cycle(4, 3, tuesday), RepeatRule.of(shifts))
        assertEquals("a cycle uses every day", Alarm.EVERY_DAY_MASK, shifts.repeatDaysMask)
        assertEquals(1, shifts.repeatEveryWeeks)
        assertEquals("steppers stay within 1 to 14", RepeatRule.Pattern.Cycle(14, 1, tuesday), RepeatRule.of(RepeatRule.cycle(shifts, 40, 0, monday)))
        assertEquals(RepeatRule.Pattern.Cycle(4, 4, monday), RepeatRule.of(RepeatRule.cycle(weekly, 4, 4, monday)))
    }
}
