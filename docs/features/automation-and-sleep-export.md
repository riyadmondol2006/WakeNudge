# Automation events and sleep export

Two small features from the competitor research (Sleep as Android, Sleep Cycle, Google and Samsung routines): WakeNudge can
tell automation apps on the phone when alarms ring, and Track my sleep can export every tracked night as a CSV file.

## 1. Events for automation apps

**Settings → Reliability and data → "Tell automation apps (Tasker, Home Assistant…) when alarms ring".** Off by default.
The switch's text says that other apps on the phone can then see when an alarm rings, is snoozed or dismissed, and its
label, and that nothing leaves the phone unless one of those apps sends it on.

When it is on, WakeNudge sends ordinary Android broadcasts that apps such as Tasker, MacroDroid, Automate or the Home
Assistant companion app can react to (turn on the lights when the alarm rings, start the coffee machine when it is
dismissed, and so on).

### For automation apps

Actions (they are the same in every build; the debug build's package name does not change them):

| Action | Sent when |
|---|---|
| `com.riyadm.wakenudge.action.ALARM_RINGING` | An alarm starts to sound: its time, a snooze coming back, a backup ring, a still-awake re-ring, or a test alarm. Not the silent sunrise glow before it. |
| `com.riyadm.wakenudge.action.ALARM_SNOOZED` | The ring was snoozed. |
| `com.riyadm.wakenudge.action.ALARM_DISMISSED` | The ring was dismissed, or ended with Emergency stop (see `emergency_stop`). |
| `com.riyadm.wakenudge.action.ALARM_MISSED` | The ring went unanswered until its ring timeout. A backup ring may follow. |
| `com.riyadm.wakenudge.action.WAKE_CHECK_PASSED` | The "Still awake?" check after a dismissal was answered. |
| `com.riyadm.wakenudge.action.WAKE_CHECK_FAILED` | The "Still awake?" check was not answered (the alarm rings again, sending `ALARM_RINGING` with `ring_kind` `wake_check_rering`). |

Extras:

| Extra | Type | On | Meaning |
|---|---|---|---|
| `alarm_id` | long | every action | The alarm's id; stable while the alarm exists. |
| `label` | String | every action | The alarm's label; empty text when it has none. |
| `scheduled_at` | long | every action | When the alarm was set to ring, epoch milliseconds. For a snooze or backup ring, the original time. |
| `test` | boolean | every action | `true` for a test alarm from Alarm Health. |
| `ring_kind` | String | `ALARM_RINGING` | `primary`, `snooze_return`, `backup`, `wake_check_rering` or `test`. |
| `snooze_until` | long | `ALARM_SNOOZED` | When the snooze ends and the alarm rings again, epoch milliseconds. |
| `emergency_stop` | boolean | `ALARM_DISMISSED` | `true` when the ring was ended with Emergency stop rather than dismissed. |

**Receiving them.** The broadcasts are implicit (no target package) and need no permission. Since Android 8, an app can
receive an implicit broadcast only with a receiver it **registers at runtime**; a receiver declared in a manifest gets
nothing. Tasker's *Event → System → Intent Received*, MacroDroid's *Intent Received* trigger and the Home Assistant
companion app's intent sensor all register at runtime, so they work while their own service is running. In Tasker, set
*Action* to one of the actions above; the extras become local variables such as `%alarm_id`, `%label` and
`%scheduled_at` (Tasker's own naming, not verified here on a phone).

**Test alarms** are sent, with `test=true` on every event, so a routine can be tried with Alarm Health's test alarm and
real routines can ignore tests by checking `test`. A test alarm has no history and no snooze: when it goes away it is
sent as `ALARM_DISMISSED` (a test alarm that timed out cannot be told apart from one that was dismissed).

**Timers** are never sent.

### How it is built

- **Off the ring path.** `AutomationBroadcaster` (`engine/automation/`) is started once by `WakeNudgeApp` on the app
  scope, like the torch flasher. While the setting is on it collects `RingSessionStore.session` read-only on
  `Dispatchers.Default`, so none of its code runs inside the call that changed the ring. It never calls `RingController`,
  never takes its lock, never writes anything, and catches everything (logged with `android.util.Log`, tag `Automation`,
  never the alarm database's diagnostics table). This is the same arrangement sleep tracking uses (ARCHITECTURE.md,
  "Sleep tracking, sleep sounds and habits: kept apart from the alarm").
- **Which change sends what** is plain Kotlin in `AutomationEvents.kt`, tested on the JVM:
  - `RingTransitions` turns each session value into steps. A ring is one (alarm id, timer id, history row): the many
    updates while it rings (louder, a mission done, a mute, a backup taking over the same ring in place) are not new
    rings. The sunrise glow and timers are never announced. A ring that goes away, or is replaced by another, yields an
    `Ended` step.
  - `RingOutcome` reads the ring's history row (as sleep tracking does, 1.5 s after the ring went away, and once more
    after 5 s if the history still says "ringing" with no snooze): dismissed → `ALARM_DISMISSED`, Emergency stop →
    `ALARM_DISMISSED` with `emergency_stop=true`, ringing with a snooze time → `ALARM_SNOOZED`, missed → `ALARM_MISSED`.
    An unreadable or missing row, a row of a different alarm, or a history that never catches up sends nothing: a wrong
    event is worse than none.
  - `WakeCheckWatch` follows the 20 most recent history rows (`HistoryRepository.observeRecent`) and sends a check that was
    pending and is now passed or failed, once. The first list it sees only sets the starting point, so switching the
    feature on never replays old checks.
- **The setting** is `AppSettings.automationEvents` (default `false`). It describes this installation, not the alarm
  setup, so it is handled like the update-check fields: a backup does not record it and a restore keeps what the phone
  has (`withUpdateStateOf` / `withoutUpdateState`). Restoring a file can therefore never start telling other apps about
  alarms.
- No new permission, no network, no manifest change: `sendBroadcast` needs none.

### Decisions

- **`ALARM_MISSED` was added** to the three events asked for. Without it an automation that reacted to
  `ALARM_RINGING` would never hear that the ring ended when nobody answered it.
- **Plain, lowercase extra names** (`alarm_id`, not `com.riyadm.wakenudge.extra.ALARM_ID`) so Tasker-style apps turn them
  into short variable names.
- **Test alarms are sent with `test=true`** rather than left out, so a user can try a routine without waiting for a real
  alarm.
- **Switching the setting on while an alarm rings** sends `ALARM_RINGING` for it at once; switching it off stops at once,
  including an outcome still waiting to be read.

### Limits

- Any app on the phone can receive these broadcasts; that is what the switch's text says, and why it is off by default.
- After a restart during a ring the ring comes back and is announced again as `ALARM_RINGING`.
- If the process dies between a ring ending and its outcome being read (about 1.5 s), that outcome is not sent.
- The history is only watched while the app's process is alive. If Android ended the process while a still-awake check
  was pending, the alarm that brings it back may record the result before the watch has taken its first look; that result
  is then not sent. (Ring events are not affected the same way: a ring always runs in a live process.)
- Broadcasts are delivered by Android in the background; the receiving app may get them a little late.

## 2. Export my nights

**Track my sleep → "Export my nights"** (shown once there is at least one night). Its text says it is a spreadsheet file
(CSV) of your sleep history, with no sound, and that it goes wherever you save it. Tapping it opens Android's file picker
(`ActivityResultContracts.CreateDocument("text/csv")`, the Storage Access Framework) with the name
`wakenudge-sleep-YYYY-MM-DD.csv`; WakeNudge writes only to the document the user creates there. No storage permission.
A snackbar then says how many nights were saved, or that the file could not be saved.

Sleep nights stay out of the backup, as before: the export is the user's own copy, made on purpose.

### The file

`domain/sleep/SleepCsv.kt`, plain Kotlin, JVM-tested. One header row, then one row per finished night, oldest first.

| Column | Value |
|---|---|
| `Date` | The day the night ended (as on the Sleep screen), `YYYY-MM-DD`. |
| `Start`, `End` | ISO 8601 with the offset in force at that moment, to the second, e.g. `2026-11-30T23:00:00+01:00`. |
| `Time in bed (min)` | End minus start. |
| `Time asleep (min)` | |
| `Time to fall asleep (min)` | Empty when no sleep was found. |
| `Awake after falling asleep (min)` | |
| `Deep (min)`, `Light (min)`, `REM (min)`, `Awake (min)` | |
| `Sleep score` | 0 to 100 from `SleepScore`; empty when the night has none (short, no estimate, no sleep found). |
| `Short` | `yes` for a night under an hour. |
| `No estimate` | `yes` when there was too little data or no movement; the estimated columns are then empty, not 0. |
| `Microphone used` | `yes` when Record snoring was on for that night. |
| `Snore clips` | Snore clips still kept for that night (clips are deleted after 7 days, so older nights show 0). |

- Durations are whole minutes, rounded half up, so decimal commas in some locales cannot mangle them.
- RFC 4180: comma-separated, CRLF line ends (the last line too); a field with a comma, quote or line break is quoted and
  its quotes doubled; text starting with `=`, `+`, `-` or `@` is written as text (none of today's values do).
- The header is fixed English so scripts can rely on it. The whole file is plain ASCII, so it is valid UTF-8 and needs no
  byte-order mark.
- Times use the phone's time zone at export time, with each moment's own offset, so a night across a clock change shows
  two offsets and its time in bed is still the real duration.
- No audio, no epochs, no raw movement data.

## How it was tested

- `SleepCsvTest` (14 tests): header, a scored night, ISO times across a DST change, seconds kept and milliseconds dropped,
  no-estimate, short and no-sleep nights, rounding, order, CRLF, RFC 4180 escaping, formula guard, file name, ASCII.
- `AutomationEventsTest` (27 tests): action and extra names, every ring transition (sunrise, timers, replacement,
  in-place backup, snooze return, tests, empty label), every outcome (dismissed, Emergency stop, snoozed, missed,
  undecided, unreadable, wrong alarm, test), the still-awake watch, and extra types.
- `AutomationSettingsTest` (3 tests): off by default (also for settings stored before the field existed), not recorded in
  a backup, and a restore keeps the phone's value.
- Each test class was run against a stub first and failed, then against the implementation.
- `:app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease`, `:app:lintDebug` and
  `:app:compileDebugAndroidTestKotlin` pass (see the report for counts).

## Not verified

Nothing here was run on a phone (the brief reserves the one phone for the integrator). Not verified:

- That Tasker (or another automation app) receives each broadcast with the extras as described, and Tasker's variable
  names for them.
- The CSV opening correctly in Google Sheets, Excel and LibreOffice, and the file picker on Android 8 and on 15+.
- The two new rows at font scale 2.0, 360 dp, right-to-left, and in light, dark and AMOLED; their TalkBack reading.

## Proposed changelog lines

```
- Automation apps such as Tasker can now react to alarms: switch on "Tell automation apps when alarms ring" in Settings to send events when an alarm rings, is snoozed, dismissed or missed, and when the still-awake check passes or fails. Off by default.
- Export my nights: Track my sleep can save every tracked night as a CSV file (times, stages, score), wherever you choose. No sound is included.
```
