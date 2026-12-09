# Nap alarm: "Ring in 20 minutes"

## What it does

The alarm list has a **Nap** button beside the round Add button. It opens a sheet with six lengths (15, 20, 30, 45, 60
and 90 min, 20 picked), the minute it will ring ("Rings at 14:35", kept current while the sheet is open), and **Start**.
Start sets an ordinary one-time alarm labelled "Nap" and shows a snackbar, "Nap alarm at 14:35", with **Undo**.

From then on the nap is an alarm like any other: it is in the list and the "Next alarm" card, on the widgets and the
Quick Settings tile, in Alarm Health and the evening check, and it can be switched off, skipped, edited or deleted from
its card. Nothing new was added to the editor or Settings.

## What the nap alarm is

Built by the pure `domain/scheduling/NapAlarm.kt` (now, length and the new-alarm defaults in, an `Alarm` out):

| Field | Value | Why |
|---|---|---|
| Time | now + the length, rounded **up** to a whole minute | never shorter than asked, never in the current minute |
| `oneTimeEpochDay` | the date of that minute | a nap across midnight rings tomorrow at 00:11, not in 24 hours |
| `repeatDaysMask` | 0 | one-time |
| `label` | "Nap" (string resource `nap_label`) | |
| `deleteAfterUse` | true | no clean-up afterwards |
| `ignoreVacation` | true | "Pause all" pushes every alarm past the vacation; a nap must ring today |
| `respectExceptions` | false | exception days must not swallow a nap (the calculator already applies them only to repeating alarms; the flag says so outright) |
| `upcomingNoticeMinutes`, `groupId` | 0, none | |
| Sound, volume, vibration, snooze, anti-oversleep | the user's new-alarm defaults (`AlarmDefaults.newAlarm`, as the editor does) | |
| Level | the default level, **capped at Normal** | see below |

### The level cap

`HardnessPresets.apply` sets every field a level owns. Easy stays Easy; Normal, Hard and No mercy (and a Custom default,
which is never stored but tolerated) all give **Normal**. What Normal means for a nap:

- **Missions:** the Mixed rotation (Focus Tap, Memory, three medium sums), as for any new Normal alarm. Easy: none.
- **Snooze:** on, 5 min, at most 3 (Easy: 10 min, 3). Snoozing does not delete the nap; dismissing does.
- **Edit lock:** 15 minutes before the ring (Easy: none), after the usual 10-minute grace following a save. A Hard
  default would have locked a 90-minute nap for its whole length after 10 minutes; this caps it at the last 15.
- **Strict options:** Emergency stop stays available, no slow way out, no lock override by mission, no still-awake check,
  no max system volume or Extra loud. `HardnessPresets.isStrict` is false, so no rehearsal is offered.

### Saving and Undo

`AlarmsViewModel.startNap` calls `AlarmActions.save`, the same path a new alarm from the editor takes: it stores the
alarm, `AlarmScheduler.schedule(id)` arms it, and `SurfaceRefresher.refreshAll()` redraws widgets and the tile. It runs in
`persist` (non-cancellable), so leaving the screen half-way cannot leave a saved but unarmed alarm. The list's group
filter is cleared, since a nap has no group and would otherwise be hidden.

**Undo** calls `AlarmActions.delete`, which deletes the row and calls `AlarmScheduler.cancel(id, byUser = true)`. The
snackbar is on screen for about ten seconds and a new alarm is editable for ten minutes after its save, so Undo is never
refused by the edit lock (tested for every length and every default level).

### What `deleteAfterUse` does (checked, unchanged)

- **Dismissed** on the ring screen or from a snoozed alarm's notification: `RingController.afterDismissal` deletes the
  alarm and cancels its trigger. If the alarm had a still-awake check (a nap never does: Normal and Easy have none), it
  would be switched off and deleted when the check ends (`WakeCheckController.deleteIfUsedUp`).
- **Not dismissed** (Emergency stop, Easy's 10-minute ring timeout, or missed while the phone was off): like any one-time
  alarm it is switched off and stays in the list, where it can be deleted from its card. Only a dismissal deletes.

## Decisions

- **Placement:** an extended FAB ("Nap" with a bed icon, secondary colours) in the FAB slot, in a row with Add. It sits
  in the band the list already keeps clear below its last card (120 dp bottom padding for the 84 dp Add button), so it
  covers no list content once scrolled to the end and never covers Add. At font scale 2.0 it is about 125 dp wide and
  56 dp high, so the row fits a 360 dp screen with room to spare; landscape only changes the height, which the row does
  not depend on. In right-to-left the Scaffold puts the row at the left edge and the row mirrors, so Add stays outermost.
  A fourth icon in the top bar was the alternative; rejected because an icon alone does not say "nap" next to Sleep.
- **The sheet scrolls**, chips wrap (`FlowRow`), and Cancel/Start wrap onto two lines if they must, so Start is always
  reachable at font scale 2.0 and in landscape.
- **Daylight saving.** A spring-forward gap needs nothing: the nap's end is an instant, and no instant falls in a gap
  (01:50 EST + 20 min = 03:10 EDT). The fall-back hour is the real edge case: an alarm stores a wall time, which the
  calculator reads at its first occurrence, so "01:10 the second time round" cannot be stored. `NapAlarm.ringAt` then
  picks the closest minute that can be stored, earlier rather than later, and later only when no earlier minute is still
  ahead (01:50 EDT + 20 min rings at 01:59 EDT, 9 minutes early; a nap started at 01:40 EST rings at 02:00 EST). This
  is the only case in which the ring differs from the sheet's rounded time, and the sheet and the snackbar show the
  minute actually stored.
- **Lengths** outside the chips (from a future caller) are held to 1–180 minutes.
- **Chips read "15 min"** like the rest of the app, with "15 minutes" as their TalkBack label.

## Files

- New: `domain/scheduling/NapAlarm.kt`, `ui/alarms/NapSheet.kt` (button and sheet), `res/values/strings_nap.xml`.
- Changed: `ui/alarms/AlarmsScreen.kt` (button in the FAB slot, sheet, snackbar), `ui/alarms/AlarmsViewModel.kt`
  (`startNap`, `undoNap`, `napRingsAt`, the `NapSet` event).
- Tests: new `NapAlarmTest` (17) and `NapAlarmFlowTest` (3); `LockCoverageTest` classifies the three new view-model
  methods (see below).
- No database, scheduling, manifest, permission, backup or settings change.

## Tests

`NapAlarmTest` was written first and run against a stub that compiled but did the wrong thing (14 of 17 failed), then
against the real code (17 of 17 pass):

- rounding up (exact minute, 1 ns, 1 s and 59.999 s past), every chip no earlier than asked and less than a minute later;
- never in the past or the current minute, also for 0, negative and `Int.MIN_VALUE` lengths; `Int.MAX_VALUE` held to 180;
- the alarm's fields; crossing midnight (and the new year); vacation (indefinite) plus exception days around today do not
  move it: `NextTriggerCalculator.next` returns exactly the nap's minute;
- spring-forward gap (New York); the fall-back hour (New York) including the last half-minute before it;
- every 13th minute of 2026 in London, New York, Lord Howe (30-minute DST) and Kolkata, and every 37th second of the
  4 hours around each 2026 clock change in New York, London and Lord Howe, against the rule above;
- the level cap for each default level: level, not strict, Emergency stop on, edit lock at most 15, no still-awake check,
  snooze on without snooze missions; a Hard default gets Normal's missions and none of Hard's; an Easy default has no
  mission and no lock; the default sound is kept.

`NapAlarmFlowTest` runs `AlarmActions` against an in-memory repository and a scheduler that arms where the calculator
says: the nap is armed for the minute the sheet showed; Undo 10 s later deletes it and cancels the trigger for every
length and default level; a Hard default does not lock a 90-minute nap an hour in, and Normal's window applies at the end.

### Guard test changed

`LockCoverageTest` lists every public method of `AlarmsViewModel` so a new button that writes alarms is noticed. Added:
`startNap` (STRENGTHENS: only adds an alarm, through `AlarmActions.save`), `undoNap` (GUARDED: it is
`AlarmActions.delete`, which the side-door test already covers), `napRingsAt` (NONE: reads the clock).

## Not verified

No phone or emulator was used (by the brief's rules). Not checked on a device: the button's look and placement at font
scale 2.0, 360 dp, landscape and RTL; TalkBack reading of the button, chips and the "Rings at" live region; light, dark
and AMOLED; the sheet over the navigation bar with gesture navigation; that the widgets and tile show the nap; a real
nap ringing, snoozing and deleting itself after dismissal.

## Phone steps

1. Default level Hard (Settings, new alarms). Alarm list: the Nap button sits left of the round + (right of it in an RTL
   language), level with it. Scroll to the end: the last card and the "Group alarms into profiles" button are fully above both buttons.
2. Tap Nap. The sheet shows 20 min selected and "Rings at" now + 20 min, rounded up. Pick 15 min: the time changes.
   Wait for the minute to turn: the time moves on.
3. Start. The sheet closes; the snackbar says "Nap alarm at HH:MM" with Undo. The card "Nap" is in the list, the Next
   alarm card shows it, the home-screen widget and the Quick Settings tile show it.
4. Tap Undo: the card disappears; Alarm Health shows no alarm for that time; the widget updates.
5. Start a 15-min nap again. Open its card: level Normal, Mixed missions, snooze 5 min. Within 10 minutes it can still be
   edited; after that it is locked until the ring (15-minute window).
6. Let it ring, snooze once, then dismiss with the missions: the card is gone.
7. Start another nap, then Pause all (vacation): the nap still shows in the Next alarm card and rings.
8. Add today as a date in Vacation and holidays: the nap still rings.
9. Repeat 1–3 at font scale 2.0 (Display size and text, largest font), in landscape, at 360 dp width (Display size
   largest on a small phone), in an RTL language, with TalkBack on, in light, dark and AMOLED themes.
10. At 23:50, start a 20-min nap: the snackbar says 00:10 (or 00:11) and the card says Tomorrow.

## Known limits

- In the repeated hour of a fall-back the nap can ring up to an hour early, or late when no earlier minute is left (see
  Decisions). Fixing it needs the alarm to store an offset, which is a database change.
- A nap that is not dismissed (Emergency stop, ring timeout, missed) stays in the list switched off, like any one-time
  alarm.
- The sheet's time is worked out when it is drawn; Start works it out again, so a minute that turns between the two moves
  the ring on by that minute. The snackbar always shows the minute saved.
- A nap has Normal's 15-minute edit lock (after the 10-minute grace). That is what the spec asks for; an Easy default
  has none.

## Proposed changelog lines

- Nap alarm: a Nap button beside Add alarm sets a one-time alarm in 15 to 90 minutes, with Undo. It rings even while
  alarms are paused or on a day off, uses your default level up to Normal, and deletes itself when you dismiss it.
