# Open an app after dismissing, and your own picture behind the ring screen

Two per-alarm options, in the alarm editor under More options, "Picture and app". They use the fields added in `9cde207`
(`Alarm.afterDismissApp`, `Alarm.ringBackground`); the database schema is unchanged.

## What was built

### Open an app when I dismiss it

- The editor row "Open an app when I dismiss it" opens a full-screen chooser of the apps on the home screen: icon and
  name, a search field (name or package, any case), one entry per app even when it has two launcher icons, sorted by
  name, WakeNudge itself left out. Icons load per row off the main thread and are cached, so a long list scrolls.
- The package name is stored. The editor shows "Opens Calendar" (the app's name), or "App not installed" when it is gone,
  disabled or has no screen to open, with "Remove app" to clear it. The More options card summary says the same.
- Package visibility uses a `<queries>` entry for `MAIN`/`LAUNCHER` intents. No `QUERY_ALL_PACKAGES`, no new permission.

**When it opens** (`engine/policy/AfterDismissPolicy`, pure):

| Ending | Opens the app? |
|---|---|
| Dismissed on the ring screen (slide, hold, missions, a volume key set to dismiss) | Yes |
| The way out (hold, or its chain of tasks) | Yes: the ring is over and the person is up |
| A "Still awake?" re-ring dismissed | Yes: the person fell asleep again and starts the morning over |
| Dismissed with a "Still awake?" check to follow | Yes, at the dismissal; the check comes later as usual, over the app |
| Snooze, ring timeout, Emergency pause | No |
| Timer, test alarm or rehearsal | No |
| Dismissed from the notification, or in Safe mode (`SafeRingActivity`) | No: no screen is in front to open it from |
| Another alarm starts ringing before it opens (a queued alarm) | No: that alarm's screen comes first |

**How it opens.** `RingActivity` notes the app just before it asks the controller to dismiss (as it already does for
"You're up") and clears it if the controller refuses. When the session has ended, after the "You're up" moment, it
opens the app's launcher activity with `FLAG_ACTIVITY_NEW_TASK`, then closes itself as before. The ring has ended by
then, so nothing waits on the app; the engine (`RingController`) is not touched. Launching from the ring screen while it
is still visible is what Android allows; a background start would be refused. It opens only if the screen is still at
least started, the app still has a launch intent and no other ring is on; otherwise nothing is opened and the
diagnostics log says why ("its app is not installed or cannot be opened", "the ring screen was no longer in front",
"another alarm is ringing", "Android refused to open its app"). The log names the alarm, never the app, since the log
can be shared.

### Picture behind the alarm

- The editor row "Picture behind the alarm" opens the system photo picker (`PickVisualMedia`, images only, no storage
  permission; on phones without the picker it falls back to the document picker, also without a permission).
- `RingPictureStore.import` decodes the picture at a power-of-two step, scales it to at most 1600 px on its long side,
  turns it upright from its EXIF orientation, and writes a JPEG (quality 85) to `filesDir/ring_backgrounds/` under a
  random 32-hex-digit name that passes `RingBackgrounds.isValidName`. It is written as `<name>.tmp` and renamed, so a copy
  cut short is never taken for a picture. The copy carries none of the original's metadata (location included).
- The editor shows a small preview, "Change picture" and "Remove picture", "Copying the picture…" while it works, and a
  snackbar if the picture cannot be used. A named picture that is not on this phone (a backup restored on another phone)
  shows "Picture missing" with "Remove picture".

**On the ring screen** (`ui/ring/RingPicture.kt`, `RingActivity`):

- The screen's first frame is today's screen. The picture is decoded afterwards on `Dispatchers.IO`, at screen size
  (`RingPictureRules.sampleSize`, cropped to fill), and only then shown.
- While a picture is shown the screen uses its dark colours (AMOLED stays AMOLED) and a dark scrim (`RingScrim`, black at
  78 %, a very dark red while the alarm is intensified for being ignored) covers it from the first frame the picture is
  ready; only the picture itself fades in under it (700 ms, none with reduced motion). Whatever is under the scrim, even a
  white picture or the light theme's gradient, every text keeps WCAG AA: `RingScrimTest` checks the dark theme's text
  colours, a tone-70 grey standing for wallpaper colours, and the lines drawn at 85 %, over a white pixel under both scrims.
- Not used for timers, nor during the silent sunrise glow (the glow is the point there); not in Safe mode.
- A missing file, storage still locked after a restart (see below), or a file that does not decode shows today's screen.
  Any failure is caught and logged; the picture never stands between the ring and the screen.
- The picture is decorative and not announced by TalkBack.

**Cleaning up.** Pictures go when no alarm uses them, whichever way that happened:

- The editor deletes copies it made and never saved (replaced, removed, or the editor left without saving), and after a
  save deletes the picture the save replaced unless another alarm still uses it (a duplicated alarm shares its copy).
- `RingPictureJanitor` watches the alarm list from app start. Once at start, then 3 minutes after the alarms last
  changed (longer than any Undo snackbar, also with Android's accessibility timeout at its 2-minute maximum), it deletes
  pictures that were in use and no longer are: an alarm deleted from the list, the editor, a group, after use, or by a
  restore. A file no alarm has ever used here (an editor about to save it, a half-written `.tmp`) is kept for a day.
  A file any alarm uses is never deleted. The rules are `RingPictureRules.toDelete`, tested on the JVM.

## Decisions and deviations

- **Opening after the "You're up" moment**, not at the instant of dismissal: the ring is already over, the moment says
  whether a still-awake check follows, and the screen is still in front, which is what lets Android start the app.
- **The way out opens the app**, and so does a dismissed still-awake re-ring. A test alarm does not: a rehearsal is a dry
  run, and its result belongs on WakeNudge's own screen.
- **Locked phone**: the app is started and sits behind the lock screen; it is in front once the phone is unlocked. The
  ring screen does not ask for the unlock itself (that would put a PIN prompt in front of someone just woken, and the
  callback would have to outlive the ring screen).
- **Credential-protected storage**: pictures are personal, so they live in `filesDir`, not device-protected storage. After
  a restart, before the first unlock, the ring screen shows without the picture. Alarms themselves are unaffected.
- **Dark colours over a picture**: the brief asked for a dark scrim with AA contrast in every theme. The light theme's text
  is dark, so over a picture the ring screen switches to the dark colours at the moment the picture is ready. The text
  colour changes in that one frame together with the scrim; the picture alone fades in.
- **A separate card** ("Picture and app") under More options, not a new `AlarmCategory`, so the new-alarm defaults and the
  category tests stay as they are, and the card can look up app names and picture files.
- **Platform `ExifInterface`**: minSdk 26 reads streams fine; the androidx library is only on the classpath transitively,
  so it is not used. The lint check is suppressed on `RingPictureStore` with that reason.
- **Package names are never logged.**

## Files outside the feature that changed

- `AndroidManifest.xml`: the `<queries>` entry for launcher apps.
- `WakeNudgeApp.kt`: starts `RingPictureJanitor` (one guarded line, on `Dispatchers.IO`).
- `ui/ring/RingActivity.kt`: loads the picture, picks the dark colours while it shows, notes and opens the app.
- `ui/ring/RingScreen.kt`: an optional `picture` parameter, drawn between the background and the content.
- `ui/edit/AlarmEditViewModel.kt`, `AlarmEditScreen.kt`: the card, picture import and clean-up, the app choice, and a
  `PictureFailed` notice.

No guard test was changed.

## How it was tested

JVM tests, each written first and watched failing against stub implementations (18 of the first 24 failed, then the
"another alarm is ringing" case failed to compile before it existed):

- `AfterDismissPolicyTest` (8): which ring kinds and endings open the app; malformed package names open nothing; opening
  needs a visible screen, a launchable app and no other ring; log lines name no package.
- `AppChoicesTest` (4): one entry per package, sorted by name, this app and malformed packages left out, blank names show
  the package, search by name or package ignoring case and surrounding spaces, a 2,000-app list.
- `RingPictureRulesTest` (9): random names always valid and distinct; stored size at most 1600 px, shape kept, never
  enlarged, at least 1 px; decode step for storing and for the screen; clean-up: dropped pictures go, unused new files
  stay a day, a shared picture is never deleted, half-written files, a clock moved back.
- `RingScrimTest` (4): the WCAG ratio, blending, AA for every ring-screen text colour over a white picture under both
  scrims (it first failed with the red scrim too light, which was darkened), and the scrim leaving the picture visible.

Instrumented, compiled but **not run** (no device for this work): `RingPictureUiTest`, the ring screen in the dark theme
over an all-white picture at font scale 2.0 still shows the label and Emergency and dismisses through the screen-reader
action.

`./gradlew :app:testDebugUnitTest`, `:app:assembleDebug`, `:app:assembleRelease` (with `verifyReflectiveConstructorsRelease`),
`:app:verifyOfflineManifestDebug`, `:app:compileDebugAndroidTestKotlin` and `:app:lintDebug` pass.

## Not verified (needs a real phone)

- The app opening after a dismissal: unlocked, locked with a PIN (it should be in front after unlocking), with a
  still-awake check following, after the way out, and not after a snooze or from the notification.
- Android 14 to 17 background-activity-start rules for this launch from a visible `showWhenLocked` activity.
- The photo picker on Android 8 to 10 (document-picker fallback) and HEIC photos.
- The picture's look and contrast on the device in light, dark and AMOLED, wallpaper colours on and off, RTL, TalkBack
  (the picture must not be announced), and the first frame appearing without waiting for the picture.
- The janitor deleting a deleted alarm's picture 3 minutes later, and Undo within that time keeping it.

## Proposed changelog lines

```
- An alarm can open an app once you dismiss it: choose it in the alarm's More options, "Picture and app". It opens
  after a dismissal or the way out on the ring screen, not after a snooze, a timer or a test.
- An alarm can show your own picture behind its ring screen, darkened so everything stays readable. Chosen with the
  system photo picker; no storage permission. Not used for timers.
```
