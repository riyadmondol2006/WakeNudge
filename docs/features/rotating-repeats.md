# Rotating repeats: every N weeks, and days on, days off

A repeating alarm can now ring every 2, 3 or 4 weeks on its chosen days, or follow a days-on, days-off rota (1 to 14
days each), from a start date. It is meant for shift workers: a 4-on-4-off rota or an early shift every other week.

## What was built

- **Model** (`domain/model/Alarm.kt`): four fields, `repeatEveryWeeks = 1`, `cycleOnDays = 0`, `cycleOffDays = 0` and
  `repeatAnchorEpochDay: Long? = null`. These defaults mean "every week", today's behaviour.
- **Rule** (`domain/scheduling/RepeatRule.kt`, pure): `of(alarm)` reads the fields as one of `Weekly`,
  `EveryWeeks(weeks, anchor)` or `Cycle(on, off, anchor)`. `allows(pattern, date)` says whether the pattern lets a day
  ring. Every N weeks counts 7-day blocks from the start date, so the "week starts on" setting has no effect. Days on,
  days off counts `on + off`-day cycles from the first day on. Before the start date, nothing rings.
- **Scheduling** (`NextTriggerCalculator`): the repeating branch gets one more `continue` after the weekday check. The
  pattern is read once per call. Skip next, exception days, holidays and vacation still apply on top, as before.
  `suppressionOfNaturalNext`, skip-next, the widgets, the tile and `rescheduleAll` all go through the calculator, so
  they follow the pattern with no change of their own.
- **Days on, days off keeps `repeatDaysMask = EVERY_DAY_MASK`**, so `isRepeating`, skip-next, exceptions, vacation and
  the widgets treat it as an ordinary repeating alarm.
- **Rotating missions** (`MissionRotation`): an alarm with a pattern counts its turns in the pattern's own rings from
  the start date (`RepeatRule.ringIndex`). Counted by weekday, a Monday alarm every 2 weeks always landed on an even
  turn and so always got the same one of two missions. Weekly alarms count exactly as before.
- **Database version 7** (`Migrations.V6_TO_V7`): three `INTEGER NOT NULL` columns with defaults 1, 0 and 0, and one
  nullable `INTEGER`. Schema exported as `app/schemas/.../7.json`. Nothing else changes.
- **Backups** (`BackupSanitizer`): a complete, in-range pattern is kept. Anything else restores as every week. A
  cycle always gets every weekday. An older backup has none of the fields and restores as every week.
- **Edit lock and skip** (`AlarmActions.save`, `AlarmEditViewModel.save`): a new pattern or start date counts as a
  schedule change. Like new days, it clears a pending "skip next" and switches the alarm on. While the alarm is locked
  the change is refused, like any other edit. `AlarmActions.save` stores the pattern as the scheduler reads it
  (`RepeatRule.normalized`).
- **Editor**: one "Pattern" row under the day chips, shown for a repeating alarm (`ui/edit/RepeatPatternRows.kt`). It
  opens a short list: Every week, Every 2 / 3 / 4 weeks, Days on, days off. Every N weeks adds "Starting" (a date, with
  "Weeks are counted from this day."). Days on, days off adds two steppers, "Days on" and "Days off" (1 to 14), and
  "First day on". The day chips and the Once / Weekdays / Weekends / Every day chips are hidden for days on, days off.
  Choosing Every week from Pattern brings them back. With any pattern other than every week, "Next rings: Mon 7,
  Wed 9, Mon 21, ..." lists the next five rings from `upcoming()`. It includes vacation, exception days and skip, and
  TalkBack reads it again when it changes. If no ring is found it says "This alarm will not ring" in the error colour.
- **Summary text** (`Formatters.repeatSummary` for the alarm card, `RepeatSummary` and `SurfaceText.repeat` for the
  widgets): "Every 2 weeks: Mon, Wed", "Every 3 weeks: Weekdays", "4 days on, 4 off".
- **Strings** in `res/values/strings_repeat.xml`, with plurals for every number.

## Decisions

- **Bad data means every week.** A missing start date, a zero or out-of-range count, a half-set cycle (on without off)
  or a start date outside 1970 to 2200 all read as plain weekly in `RepeatRule.of`. The calculator, the summaries, the
  rotation, the sanitizer and `AlarmActions.save` all use that one reading, so they cannot disagree.
- **"Clamp" in a backup means reset to weekly, not coerce.** Turning "every 9 weeks" into "every 4 weeks" would invent
  a schedule nobody chose. Weekly rings more often, never less. The sanitizer counts it as an adjusted value (the
  existing generic warning).
- **A cycle wins over a stray week count.** If both are set, the complete cycle is used. A one-time alarm ignores
  every pattern field. Tapping Once, or clearing the last day chip, resets the pattern.
- **Default start date**: the day the alarm would ring next as a weekly alarm (for days on, days off, as a daily alarm),
  or today. Switching between 2, 3 and 4 weeks, or to days on, days off, keeps a start date already set.
- **A new cycle starts at 4 on, 4 off**, the spec's example.
- **The start date can be up to a year back** (a rota that is already running) **or a year ahead**, so the first ring
  is always inside the calculator's 400-day horizon. Every 4 weeks and 14 on, 14 off are found inside that horizon
  even after 3 weeks of exception days (tested).
- **"Next rings" is shown only for a pattern other than every week.** For a weekly alarm the time card above already
  lists the next three rings. Showing them twice would add clutter to the first screen.
- **The Pattern row appears only for a repeating alarm.** A one-time alarm has no pattern. To reach days on, days off
  from a new alarm, pick any day or Every day first.
- **The editor's day picker for the start date** uses the existing Material date picker in a dialog, like the one-time
  date.

## Files outside my area that I changed

- `widget/SurfaceText.kt`: the `when` over `RepeatSummary` must cover the two new summaries (two lines).
- `data/backup/BackupSanitizer.kt`: the spec requires clamping the four fields (see above).
- `ui/edit/RepeatPatternRows.kt` is new. It holds the Pattern rows so `AlarmEditScreen.kt` changes stay small.
- Tests: `BackupTestSupport.kt` (the shared `Sample` gains an every-2-weeks alarm and a 4-on-4-off alarm, so every
  backup round-trip test now covers both), `BackupManagerTest.kt` (the imported alarm count in one test goes from 3
  to 5 for those two alarms), `LockCoverageTest.kt`, `HardnessPresetsTest.kt`, `WidgetLogicTest.kt`,
  `MissionRotationTest.kt` (cases added, none changed).

No guard test was weakened. `MigrationDefaultsTest` gained a version-7 case. `DatabaseMigrationTest` gained
`version6To7KeepsEveryAlarmRepeatingEveryWeek` and `anInstallFromVersion1ReachesVersion7`.

## How it was tested

JVM, all written before the code they test, and seen failing first where the code did not exist yet:

- `RepeatRuleTest` (13): blocks counted from the start date, cycles, nothing before the start date, 15 corrupt
  combinations reading as weekly, the limits, `normalized`, `ringIndex` counting rings one by one (including a start
  date in the middle of a week), `samePattern`, and the editor helpers.
- `NextTriggerCalculatorTest` (+13):
  - **Defaults give identical output to today across 400 days for every mask.** All 127 masks and four starting points
    (including a year end, a leap year and a DST week in New York) are compared with a separate copy of the old weekly
    rule over the whole 400-day horizon. `next()` is also compared day by day for 400 days for three masks.
  - **Corrupt or missing pattern data rings weekly.** 12 corrupt alarms give exactly the weekly list.
  - Other cases: every 2, 3 and 4 weeks across the new year, a start date in the future and in the past, days on and
    days off across the new year, the longest patterns inside the horizon, the spring-forward gap and the fall-back
    overlap in New York, skip next on a pattern, exception days, vacation ending on an off day, and a one-time alarm
    with stray fields.
- `MissionRotationTest` (+1): every 2 weeks, every 4 weeks, 7 on 7 off and 3 on 4 off never repeat a mission on two
  rings in a row.
- `MigrationDefaultsTest` (+1): the migration adds exactly the four columns in `7.json`. Their SQL defaults match a new
  Kotlin `Alarm`, and history gains nothing.
- `BackupSanitizerTest` (+2), `LockCoverageTest` (+2), `HardnessPresetsTest` (+1), `WidgetLogicTest` (+1), and the
  existing backup round trips with the two new sample alarms.

Instrumented (compiled with `:app:compileDebugAndroidTestKotlin`, **not run**: no device was used, as the brief asks):
`DatabaseMigrationTest.version6To7KeepsEveryAlarmRepeatingEveryWeek` and `anInstallFromVersion1ReachesVersion7`.

## Not verified

- The two instrumented migration tests on a device, and an app update from 1.0.140 with real alarms.
- The editor on a phone: layout at font scale 2.0, a 360 dp width, right-to-left, light, dark and AMOLED, and
  TalkBack reading of the Pattern list, the steppers and "Next rings".
- A real ring on a pattern day, and no ring on an off day.

## Phone steps

1. Install over 1.0.140 with a few alarms set. Open the app: every alarm is still there with the same days, and
   Alarm Health shows nothing new.
2. Make a new alarm for 2 minutes from now and tap today's day chip. A "Pattern" row appears under the chips, set to
   "Every week". No "Next rings" line is shown.
3. Tap Pattern and choose "Every 2 weeks". "Starting" shows today. "Next rings" lists today, then the same weekday
   two weeks later, and so on. Save. The card says "Every 2 weeks: <day>". Wait for the ring: it rings.
4. Edit it and set Starting to tomorrow. "Next rings" now begins one week from today, because today's weekday is the
   last day of the block that starts tomorrow. Save. The list widget and the next-alarm widget show that day too.
5. Make an alarm with Every day, Pattern "Days on, days off". The day chips disappear. Set 2 on, 1 off, with today as
   the first day on. "Next rings" shows today, tomorrow, then skips a day. Save. The card says "2 days on, 1 off".
6. On that alarm, use "Skip next" from the list: only today's ring is skipped, and the card's next ring is tomorrow.
7. Take a repeating alarm with an edit lock (More options), saved more than 10 minutes ago and now inside its lock
   window. Its editor opens read-only, and a Pattern change cannot be saved without proving you are awake.
8. Export a backup, delete the alarms, restore. Both patterns come back with their start dates.
9. Repeat step 5 at font scale 2.0, in right-to-left (Arabic), and with TalkBack. Pattern is read as a button with its
   value, the choices as radio buttons, the steppers as "Decrease/Increase Days on", and "Next rings" is read again
   after a stepper tap.

## Known limits

- An app older than this one, restoring a backup made by this one, ignores the new fields: an every-N-weeks alarm
  becomes weekly and a days-on, days-off alarm rings every day. It rings more often, never less.
- The start date picker allows one year back and one year ahead.
- Holidays and exception days do not shift a rota. An "on" day that is a holiday is simply skipped, as for any
  alarm that skips holidays.
- The week count ignores the "week starts on" setting on purpose: weeks are 7-day blocks from the start date.

## Proposed changelog lines

- New: repeat an alarm every 2, 3 or 4 weeks, or as days on, days off (1 to 14 each), from a start date. Set it with
  "Pattern" under the day chips; "Next rings" shows the next five rings before you save.
- Rotating missions now change ring by ring for alarms with a repeat pattern.
- The database moves to version 7. Every existing alarm keeps repeating every week as before.
