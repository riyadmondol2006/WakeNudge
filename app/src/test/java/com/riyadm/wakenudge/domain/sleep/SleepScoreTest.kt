package com.riyadm.wakenudge.domain.sleep

import com.riyadm.wakenudge.domain.sleep.SleepScore.Band
import com.riyadm.wakenudge.domain.sleep.SleepScore.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SleepScoreTest {
    private val min = 60_000L
    private val hour = 60 * min

    private fun summary(
        asleep: Long,
        inBed: Long = asleep + 30 * min,
        latency: Long? = 10 * min,
        awakeAfter: Long = 10 * min,
        verdict: NightVerdict = NightVerdict.OK,
        short: Boolean = false,
    ) = NightSummary(verdict, emptyList(), inBed, asleep, latency, awakeAfter, 0, 0, 0, 0, short)

    @Test fun `a long calm night scores full marks`() {
        val score = SleepScore.of(summary(asleep = 8 * hour))!!
        assertEquals(100, score.total)
        assertEquals(Band.GREAT, score.band)
        assertEquals(Part.entries.associateWith { it.max }, score.parts)
    }

    @Test fun `the parts add up to the total and to at most 100`() {
        assertEquals(100, Part.entries.sumOf { it.max })
        val score = SleepScore.of(summary(asleep = 5 * hour + 30 * min, inBed = 7 * hour, latency = 40 * min, awakeAfter = 55 * min))!!
        assertEquals(score.parts.values.sum(), score.total)
    }

    @Test fun `each part is a straight line between its ends`() {
        // 5 h 30 min is halfway from 4 h to 7 h: 20 of 40.
        val s = SleepScore.of(summary(asleep = 5 * hour + 30 * min, inBed = 7 * hour, latency = 40 * min, awakeAfter = 55 * min))!!
        assertEquals(20, s.parts[Part.ASLEEP])
        // 40 min is halfway from 20 to 60: 7.5 of 15, rounded half up.
        assertEquals(8, s.parts[Part.LATENCY])
        // 55 min is halfway from 20 to 90: 10 of 20.
        assertEquals(10, s.parts[Part.AWAKE])
        // 5.5 of 7 h is 0.786: (0.786 - 0.6) / 0.3 of 25 = 15.5, rounded to 15 or 16.
        assertEquals(15.0, s.parts[Part.EFFICIENCY]!!.toDouble(), 1.0)
    }

    @Test fun `the ends of each part`() {
        val worst = SleepScore.of(summary(asleep = 3 * hour, inBed = 8 * hour, latency = 90 * min, awakeAfter = 2 * hour))!!
        assertEquals(0, worst.total)
        assertEquals(Band.POOR, worst.band)
        val edges = SleepScore.of(summary(asleep = 7 * hour, inBed = 7 * hour + 46 * min, latency = 20 * min, awakeAfter = 20 * min))!!
        assertEquals(40, edges.parts[Part.ASLEEP])
        assertEquals(15, edges.parts[Part.LATENCY])
        assertEquals(20, edges.parts[Part.AWAKE])
        assertEquals(25, edges.parts[Part.EFFICIENCY])
    }

    @Test fun `long sleep loses a little, never more than 12 points`() {
        assertEquals(40, SleepScore.of(summary(asleep = 9 * hour))!!.parts[Part.ASLEEP])
        assertEquals(36, SleepScore.of(summary(asleep = 10 * hour))!!.parts[Part.ASLEEP])
        assertEquals(28, SleepScore.of(summary(asleep = 14 * hour))!!.parts[Part.ASLEEP])
    }

    @Test fun `no score without an estimate, for a short night, or when no sleep was found`() {
        assertNull(SleepScore.of(summary(asleep = 0, verdict = NightVerdict.TOO_LITTLE_DATA)))
        assertNull(SleepScore.of(summary(asleep = 0, verdict = NightVerdict.NO_MOVEMENT)))
        assertNull(SleepScore.of(summary(asleep = 40 * min, short = true)))
        assertNull(SleepScore.of(summary(asleep = 0, latency = null)))
        assertNull(SleepScore.of(summary(asleep = 0, inBed = 0)))
    }

    @Test fun `bands`() {
        assertEquals(Band.GREAT, SleepScore.bandOf(85))
        assertEquals(Band.GOOD, SleepScore.bandOf(84))
        assertEquals(Band.GOOD, SleepScore.bandOf(70))
        assertEquals(Band.FAIR, SleepScore.bandOf(69))
        assertEquals(Band.FAIR, SleepScore.bandOf(50))
        assertEquals(Band.POOR, SleepScore.bandOf(49))
    }

    @Test fun `the week's average leaves out nights without a score`() {
        fun night(id: Long, s: NightSummary) = Night(id, 0, s.inBedMs, s, usedMicrophone = false)
        val full = night(1, summary(asleep = 8 * hour))
        val worst = night(2, summary(asleep = 3 * hour, inBed = 8 * hour, latency = 90 * min, awakeAfter = 2 * hour))
        val none = night(3, summary(asleep = 40 * min, short = true))
        assertEquals(50, SleepScore.average(listOf(full, worst, none)))
        assertNull(SleepScore.average(listOf(none)))
        assertNull(SleepScore.average(emptyList()))
    }
}
