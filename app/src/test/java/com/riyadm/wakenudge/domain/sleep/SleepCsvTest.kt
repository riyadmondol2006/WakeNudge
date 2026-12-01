package com.riyadm.wakenudge.domain.sleep

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepCsvTest {
    private val min = 60_000L
    private val hour = 60 * min
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun at(text: String, zone: ZoneId = berlin) = ZonedDateTime.of(java.time.LocalDateTime.parse(text), zone).toInstant().toEpochMilli()

    private fun night(
        id: Long = 1,
        start: Long = at("2026-11-30T23:00:00"),
        inBed: Long = 8 * hour,
        summary: NightSummary = NightSummary(
            NightVerdict.OK, emptyList(), inBedMs = inBed, asleepMs = 7 * hour, latencyMs = 15 * min, awakeAfterOnsetMs = 10 * min,
            deepMs = 90 * min, lightMs = 4 * hour, remMs = 90 * min, awakeMs = 60 * min, short = false,
        ),
        mic: Boolean = true,
    ) = Night(id, start, start + inBed, summary, mic)

    private fun lines(csv: String) = csv.split("\r\n").dropLastWhile { it.isEmpty() }

    @Test fun `the header names every column once, in order`() {
        assertEquals(
            listOf(
                "Date", "Start", "End", "Time in bed (min)", "Time asleep (min)", "Time to fall asleep (min)",
                "Awake after falling asleep (min)", "Deep (min)", "Light (min)", "REM (min)", "Awake (min)", "Sleep score",
                "Short", "No estimate", "Microphone used", "Snore clips",
            ),
            SleepCsv.HEADER,
        )
        assertEquals(SleepCsv.HEADER.joinToString(","), lines(SleepCsv.build(emptyList(), berlin)).single())
    }

    @Test fun `a scored night is one row with ISO times, whole minutes and its score`() {
        val n = night()
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(n, snoreClips = 2)), berlin))[1].split(",")
        assertEquals(SleepCsv.HEADER.size, row.size)
        assertEquals("2026-12-01", row[0]) // a night belongs to the day it ended
        assertEquals("2026-11-30T23:00:00+01:00", row[1])
        assertEquals("2026-12-01T07:00:00+01:00", row[2])
        assertEquals(listOf("480", "420", "15", "10", "90", "240", "90", "60"), row.subList(3, 11))
        assertEquals(SleepScore.of(n.summary)!!.total.toString(), row[11])
        assertEquals(listOf("no", "no", "yes", "2"), row.subList(12, 16))
    }

    @Test fun `the offset is the one in force at that moment, across a clock change`() {
        // Europe/Berlin leaves summer time on 2026-10-25 at 03:00.
        val start = at("2026-10-24T23:30:00")
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(start = start), 0)), berlin))[1].split(",")
        assertEquals("2026-10-24T23:30:00+02:00", row[1])
        assertEquals("2026-10-25T06:30:00+01:00", row[2])
        assertEquals("480", row[3]) // time in bed is the real duration, not the clock difference
    }

    @Test fun `seconds are kept and milliseconds dropped`() {
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(start = at("2026-11-30T23:00:07") + 450), 0)), berlin))[1].split(",")
        assertEquals("2026-11-30T23:00:07+01:00", row[1])
    }

    @Test fun `a night without an estimate leaves the estimated columns empty, not zero`() {
        val none = NightSummary.none(NightVerdict.TOO_LITTLE_DATA, 3 * hour, short = false)
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(inBed = 3 * hour, summary = none, mic = false), 0)), berlin))[1].split(",")
        assertEquals("180", row[3])
        assertEquals(List(8) { "" }, row.subList(4, 12))
        assertEquals(listOf("no", "yes", "no", "0"), row.subList(12, 16))
    }

    @Test fun `a short night is flagged and has no score`() {
        val summary = NightSummary(NightVerdict.OK, emptyList(), 40 * min, 30 * min, 5 * min, 0, 10 * min, 20 * min, 0, 10 * min, short = true)
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(inBed = 40 * min, summary = summary), 0)), berlin))[1].split(",")
        assertEquals("30", row[4])
        assertEquals("", row[11])
        assertEquals("yes", row[12])
        assertEquals("no", row[13])
    }

    @Test fun `no sleep found leaves the time to fall asleep and the score empty`() {
        val summary = NightSummary(NightVerdict.OK, emptyList(), 2 * hour, 0, null, 0, 0, 0, 0, 2 * hour, short = false)
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(inBed = 2 * hour, summary = summary), 0)), berlin))[1].split(",")
        assertEquals("0", row[4])
        assertEquals("", row[5])
        assertEquals("", row[11])
    }

    @Test fun `minutes round half up`() {
        val summary = NightSummary(NightVerdict.OK, emptyList(), 8 * hour, 7 * hour + 30_000, 29_999, 0, 0, 0, 0, 0, short = false)
        val row = lines(SleepCsv.build(listOf(SleepCsv.Row(night(summary = summary), 0)), berlin))[1].split(",")
        assertEquals("421", row[4])
        assertEquals("0", row[5])
    }

    @Test fun `rows come oldest first whatever order they are given in`() {
        val older = night(id = 1, start = at("2026-11-28T23:00:00"))
        val newer = night(id = 2, start = at("2026-11-29T23:00:00"))
        val csv = lines(SleepCsv.build(listOf(SleepCsv.Row(newer, 0), SleepCsv.Row(older, 0)), berlin))
        assertEquals(3, csv.size)
        assertTrue(csv[1].startsWith("2026-11-29,"))
        assertTrue(csv[2].startsWith("2026-11-30,"))
    }

    @Test fun `lines end with CRLF, including the last`() {
        val csv = SleepCsv.build(listOf(SleepCsv.Row(night(), 0)), berlin)
        assertTrue(csv.endsWith("\r\n"))
        assertFalse(csv.replace("\r\n", "").contains('\n'))
        assertFalse(csv.replace("\r\n", "").contains('\r'))
    }

    @Test fun `escaping follows RFC 4180`() {
        assertEquals("plain", SleepCsv.escape("plain"))
        assertEquals("\"a,b\"", SleepCsv.escape("a,b"))
        assertEquals("\"say \"\"hi\"\"\"", SleepCsv.escape("say \"hi\""))
        assertEquals("\"two\nlines\"", SleepCsv.escape("two\nlines"))
        assertEquals("\"cr\rhere\"", SleepCsv.escape("cr\rhere"))
        assertEquals("", SleepCsv.escape(""))
    }

    @Test fun `text a spreadsheet would run as a formula is quoted as text`() {
        for (risky in listOf("=1+1", "+1", "-1", "@SUM(A1)")) {
            val escaped = SleepCsv.escape(risky)
            assertTrue("$risky -> $escaped", escaped.startsWith("'") || escaped.startsWith("\"'"))
        }
    }

    @Test fun `the file name carries the date`() {
        assertEquals("wakenudge-sleep-2026-12-01.csv", SleepCsv.fileName(LocalDate.of(2026, 12, 1)))
    }

    @Test fun `the output is plain ASCII, so any spreadsheet reads it as UTF-8`() {
        val csv = SleepCsv.build(listOf(SleepCsv.Row(night(), 3)), ZoneId.of("Asia/Kolkata"))
        assertTrue(csv.all { it.code < 128 })
    }
}
