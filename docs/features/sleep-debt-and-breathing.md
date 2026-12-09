# Sleep debt and Breathe

Two additions to the Sleep screen, both offline, with no new permission, no database change and no alarm code touched.

## What was built

### Sleep debt

A small card right under the sleep score card:

- "Sleep debt: 5 h 40 min", then "From 9 tracked nights in the last 14 days, against a need of 8 h." and the footnote
  "An estimate from movement, for comparing your own weeks. Not medical advice."
- "No sleep debt" when the total is zero.
- With fewer than 5 tracked days: "Track 5 nights to see your sleep debt", and "3 tracked nights in the last 14 days so
  far." No number, and no footnote.
- **Change** opens a "Sleep need" dialog with a stepper from 5 to 11 hours in 15-minute steps. Each step is saved at
  once to the existing `BedtimeSettings.sleepGoalMinutes`, which was already in the backup and sanitised (2 to 18 hours)
  but not shown or used anywhere.

The rule is `SleepDebt.of(nights, needMinutes, today, zone)` in `domain/sleep/SleepDebt.kt`:

- The window is today and the 13 days before it.
- A night belongs to the day it ended (`SleepWeeks.nightDate`), the same as the weekly report.
- A day is **tracked** when it has a night (a session that is not short) with an estimate. Naps with an estimate on that
  day are added to it.
- Untracked days are left out, never counted as no sleep.
- Debt = the sum over tracked days of (need − asleep), floored at zero. A long night pays back some of a short one; the
  total never goes negative.

### Breathe

A **Breathe** row next to Sleep sounds ("A way to wind down. Not a treatment."), opening a full-screen dark page:

- Choose a rhythm (Slow 4 in / 6 out, the default; Box 4-4-4-4; 4-7-8) and a length (1, 3 or 5 minutes; 3 is the
  default), then Start.
- A circle grows on the way in, stays big on a hold, shrinks on the way out and stays small on the second hold of Box.
  One word in the middle: In, Hold or Out. A Stop button underneath.
- With system animations off (reduced motion) or a screen reader on, the circle stays still and a text countdown of the
  phase's seconds is shown, with "About 2 min left" underneath. The word is a polite live region, so TalkBack says each
  change once; the countdown is not, so it does not talk every second.
- No sound, so it works over sleep sounds. A soft tick (`WakeHaptics.click`) on each phase change, following the app's
  Haptic feedback setting, and one at the end. The page says which, under Start.
- At the end: "Done. Good night." for 3 seconds, then back to the Sleep screen.

The pacing is `BreathPacer.phaseAt(elapsedMs, rhythm)` in `domain/sleep/BreathPacer.kt`: pure arithmetic on the time
since Start (`SystemClock.elapsedRealtime`), so a slow frame or a recomposition cannot put it out of step.

## Decisions

- **The debt card is its own card under the score card**, not inside it, so the score card and its Track my sleep
  button are unchanged and the screen still reads top to bottom: score, debt, report / sounds / breathe, planner.
- **A day with only a nap is left out.** The spec says naps are summed and untracked days left out. A day whose night was
  not tracked but that has a 40-minute nap would otherwise read as a day of 40 minutes' sleep and add 7 hours of debt.
  So a day needs a non-short session with an estimate to count, and naps add to such a day.
- **Surplus offsets debt; only the total is floored.** "Floored at zero" is applied to the sum, not per day.
- **The need stepper does not call `scheduler.refreshBedtime()`.** `SleepViewModel.updateBedtime` does, because the
  bedtime reminder reads the other bedtime fields. Nothing but this card reads `sleepGoalMinutes` (checked by search), so
  `stepSleepNeed` only writes the setting. A stored value off the 15-minute grid or outside 5 to 11 hours (a backup may
  hold 2 to 18 hours) is shown as it is and comes back onto the grid with the first step.
- **A session is whole breaths**, the number closest to the chosen length, so it always ends after an out-breath (or the
  hold after it). Slow is exactly 1, 3 or 5 minutes; Box is 64 s, 2:56 and 5:04; 4-7-8 is 57 s, 2:51 and 5:04.
- **Keep-screen-on is `View.keepScreenOn` on the Compose view**, set only while a session runs and cleared when the
  session ends, is stopped, or the page goes. No window flag, no wake lock, no service.
- **Leaving ends the session.** When the page stops (Home, another app, the power button, a ring screen on top), the
  session is reset to the start page, so nothing runs or vibrates in the background. MainActivity handles rotation
  itself, so turning the phone does not stop a session.
- **Closing on a ring.** `BreatheViewModel` reads `RingSessionStore.session` and nothing else of the alarm engine. The
  page closes as soon as it is non-null, including when it was opened during a ring. The collection is deliberately not
  lifecycle-bound, so it closes behind the ring screen; the route's `onClose` pops only its own back-stack entry, so a
  ring and the end of a session together cannot pop the Sleep screen as well. It uses no `dropUnlessResumed`, which
  would drop the close while the ring screen covers the app.
- **The dark page** uses the user's dark scheme if the app is dark, otherwise the app's own dark scheme, both with
  pure-black surfaces; the status and navigation bar icons are made light while it is shown and put back after.

## Files

- New: `domain/sleep/SleepDebt.kt`, `domain/sleep/BreathPacer.kt`, `ui/sleep/SleepDebtCard.kt`,
  `ui/breathe/BreatheScreen.kt` (screen and its view model), `res/values/strings_sleepdebt_breathe.xml`.
- Changed: `ui/sleep/SleepViewModel.kt` (`sleepDebt`, `stepSleepNeed`), `ui/sleep/SleepScreen.kt` (the card, the
  Breathe row, an `onOpenBreathe` parameter).
- Shared, minimal: `ui/nav/Routes.kt` (`BreatheRoute`), `ui/AppRoot.kt` (the route, and `onOpenBreathe` on the Sleep
  screen).
- Tests: `SleepDebtTest` (13), `BreathPacerTest` (13), instrumented `BreatheUiTest` (4, compiled, not run).

## Limits

- The debt is only as good as the movement estimate, and only counts nights that were tracked. Nights slept without
  tracking simply do not count, which can make the number look better or worse than the user's real fortnight.
- The window starts from the day the Sleep screen was opened; a screen left open across midnight shows yesterday's window
  until it is opened again (the score card already behaves the same way).
- The vibration uses the view's haptic feedback, so the phone's own "touch feedback" setting can also silence it, and
  some phones make `ContextClick` very faint.
- The screen reader check (`isTouchExplorationEnabled`) and reduced motion are read when a session starts, not while it
  runs.
- If Android kills the app while it is in the background during a session, the restored page may show "Done. Good night."
  briefly and close (the saved start time is in the past). Harmless.

## How it was tested

- JVM: `SleepDebtTest` covers the 14-day window at both ends, the day a night belongs to (including across time zones),
  naps on tracked days, nap-only days, nights without an estimate, the 5-day threshold, surplus paying back, the floor at
  zero, the need setting and the stepper's grid and range. `BreathPacerTest` covers each rhythm's phases and cycle,
  the words, the countdown, the circle size, time before the start, the total of every rhythm and length, ending on the
  last step of a breath, the time left, and one key change per phase.
- Instrumented (compiles with `:app:compileDebugAndroidTestKotlin`; **not run**, as the brief forbids using the phone):
  `BreatheUiTest` checks that the page closes when a ring starts during a session and when opened during a ring, that
  `keepScreenOn` is on only while a session runs, and that Start is reachable at font scale 2.0.
- `HonestClaimsTest` and `OfflineClaimsTest` pass with the new strings (no "100%", no guarantees, no medical claims).

## Not verified

Nothing here has run on a phone: the look of both features, light/dark/AMOLED, RTL, font scale 2.0 at 360 dp, TalkBack,
the vibration, the screen staying on, and closing behind a real ring.

## Phone steps

1. Sleep screen with fewer than 5 tracked nights in the last 14 days: under the score card, "Track 5 nights to see your
   sleep debt" and the count so far. With 5 or more: "Sleep debt: …" (or "No sleep debt"), the nights line and the
   footnote.
2. Tap **Change**: the Sleep need dialog. Step down to 5 h and up to 11 h; the buttons stop at each end, and the card's
   number and "need of …" change at once. Close with Done, leave and come back: the value stayed.
3. Optional check of the rule: in Report, Sleep, note each night's "asleep" for the last two weeks, and compare the sum of
   (need − asleep) with the card.
4. Tap **Breathe**: dark page in every theme (light, dark, AMOLED), light status bar icons. Pick Box and 1 min, Start.
   The circle grows on In, holds, shrinks on Out, holds small; one soft tick at each change (Haptic feedback on). The
   screen does not time out (set the screen timeout to 15 s to see it). After 64 s: "Done. Good night.", then back to the
   Sleep screen; the screen times out normally again.
5. Turn Haptic feedback off in Settings, Appearance and format: the note under Start says no vibration, and there is none.
6. Start a session, press Home, come back: the start page, not a running session. Same with the power button.
7. Start a session and press Stop: start page, and the screen times out normally.
8. With a test alarm or a 1-minute timer due: start a 3-minute session and wait. The ring screen comes up; after
   dismissing it, the app is on the Sleep screen, not the Breathe page. Also open Breathe while the alarm is ringing
   (from the notification's app open, if possible): it closes at once.
9. Turn off animations (Accessibility, Remove animations): the circle stays still and a seconds countdown and "About N min
   left" appear. Same with TalkBack on; TalkBack reads In / Hold / Out once per change, not every second.
10. Font size at the largest and display size larger, 360 dp wide; and an RTL language: the debt card, the Sleep need
    dialog and the Breathe start page fit and scroll; the back arrow points the right way.

## Proposed changelog lines

```
### Added
- **Sleep debt** on the Sleep screen: how far your tracked sleep fell short of your sleep need over the last 14 days,
  from tracked nights only (naps on those days count). Shown after 5 tracked nights. Change your sleep need there, from 5
  to 11 hours. An estimate from movement for comparing your own weeks, not medical advice
- **Breathe** on the Sleep screen: slow (4 in, 6 out), box or 4-7-8 breathing for 1, 3 or 5 minutes, with a circle that
  grows and shrinks, or a text countdown with animations off or a screen reader on. No sound; a soft vibration on each
  change if Haptic feedback is on. The screen stays on only during the session, and the page closes if an alarm or a
  timer rings
```
