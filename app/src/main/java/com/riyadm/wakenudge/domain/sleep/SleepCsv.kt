package com.riyadm.wakenudge.domain.sleep

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * "Export my nights": every tracked night as one CSV row, for a spreadsheet. Plain Kotlin, so every column is tested on the
 * JVM; the screen only hands the text to the file the user picked.
 *
 * - RFC 4180: comma-separated, CRLF line ends (the last line too), fields with a comma, quote or line break quoted, quotes
 *   doubled. Text that a spreadsheet would run as a formula (`=`, `+`, `-`, `@` first) is written as text.
 * - The header is fixed English, so scripts can rely on it; the file is plain ASCII, so it reads as UTF-8 everywhere.
 * - Times are ISO 8601 with the offset in force at that moment in [build]'s zone, to the second. Durations are whole
 *   minutes, rounded half up. A night belongs to the day it ended on, as on the Sleep screen.
 * - What the tracker estimates is left empty, not 0, when there is no estimate; the score is empty when the night has none
 *   (see [SleepScore.of]). Flags are `yes` or `no`.
 */
object SleepCsv {
    /** One night and how many of its snore clips are still kept (clips are deleted after seven days). */
    data class Row(val night: Night, val snoreClips: Int)

    val HEADER: List<String> = listOf(
        "Date", "Start", "End", "Time in bed (min)", "Time asleep (min)", "Time to fall asleep (min)",
        "Awake after falling asleep (min)", "Deep (min)", "Light (min)", "REM (min)", "Awake (min)", "Sleep score",
        "Short", "No estimate", "Microphone used", "Snore clips",
    )

    private const val EOL = "\r\n"
    private const val MINUTE = 60_000L
    private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_OFFSET_DATE_TIME

    fun build(rows: List<Row>, zone: ZoneId): String = buildString {
        line(HEADER)
        for (row in rows.sortedWith(compareBy({ it.night.startedAt }, { it.night.sessionId }))) line(fields(row, zone))
    }

    private fun StringBuilder.line(fields: List<String>) {
        fields.joinTo(this, ",") { escape(it) }
        append(EOL)
    }

    private fun fields(row: Row, zone: ZoneId): List<String> {
        val n = row.night
        val s = n.summary
        val estimated = s.hasEstimate
        fun est(ms: Long) = if (estimated) minutes(ms) else ""
        val end = Instant.ofEpochMilli(n.endedAt).atZone(zone)
        return listOf(
            end.toLocalDate().toString(),
            time(n.startedAt, zone),
            time(n.endedAt, zone),
            minutes(n.endedAt - n.startedAt),
            est(s.asleepMs),
            if (estimated) s.latencyMs?.let { minutes(it) }.orEmpty() else "",
            est(s.awakeAfterOnsetMs),
            est(s.deepMs),
            est(s.lightMs),
            est(s.remMs),
            est(s.awakeMs),
            SleepScore.of(s)?.total?.toString().orEmpty(),
            flag(n.short),
            flag(!estimated),
            flag(n.usedMicrophone),
            row.snoreClips.coerceAtLeast(0).toString(),
        )
    }

    private fun time(ms: Long, zone: ZoneId): String = ISO.format(Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).atZone(zone).toOffsetDateTime())

    private fun minutes(ms: Long): String = ((ms.coerceAtLeast(0) + MINUTE / 2) / MINUTE).toString()

    private fun flag(on: Boolean) = if (on) "yes" else "no"

    /** One field as RFC 4180 wants it, with formula-like text turned into text. */
    fun escape(field: String): String {
        val safe = if (field.isNotEmpty() && field[0] in "=+-@") "'$field" else field
        val quote = safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (quote) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    fun fileName(today: LocalDate): String = "wakenudge-sleep-$today.csv"
}
