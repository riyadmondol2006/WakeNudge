# Record your own alarm sound

Feature 2 of the five-feature round (spec: "Record your own alarm sound"). No database change, no new permission, no new
service, no new option on the editor's first screen.

## What it does

In the sound picker, **One sound**, under "More sounds", a new button **Record my own…** sits under "A file from my
device…". It opens a sheet:

- **Record** / **Stop**: one tap each, nothing to hold. While recording: a level meter and `00:07 / 00:30`. The take
  stops by itself at 30 seconds.
- After Stop the take is judged and saved ("Saving…"), then: **My recording, 12 s**, **Play**, **Record again** (the
  big button) and **Use this**.
- **Use this** makes it the alarm's sound. The editor row then reads "My recording, 12 s"; if the file has gone it reads
  "Recording missing", and the picker adds "The recording isn't on this phone. The built-in tone plays instead."
- The sheet always shows "Used only while you record. The recording stays on this phone." The microphone permission is
  asked for on the first tap of Record. Declined, the sheet says "The microphone isn't allowed. You can allow it in the
  app's settings." with an **App settings** button.

The button appears in the alarm editor and on the new-alarm defaults page (both use `SoundRow`). The timer sound picker in
Settings does not offer it (`SoundPickerSheet(allowRecording = false)` by default).

## Decisions

### Where the file lives and how the alarm points at it

**Credential-protected `filesDir/recorded_sounds/<32 hex>_<seconds>.m4a`, referenced as a `file://` URI in
`SoundSettings.uri` with `SoundSource.CUSTOM`.** Reasons, after reading the ring path:

- `AlarmAudioEngine.prepare` does `MediaPlayer.setDataSource(context, Uri.parse(uri))`. For the `file` scheme,
  `MediaPlayer` opens the path in the app's own process (a `FileInputStream`, then the descriptor), so an app-private
  file plays with **no engine change** and no provider. Nothing passes the alarm's URI out of the process (the
  notification sounds use `DEFAULT_ALARM_ALERT_URI`), so there is no `FileUriExposedException` risk.
- When the file cannot be opened, `prepare` catches the error and returns null, and `playWithFallback` moves to the next
  candidate: the bundled default tone, then the system alarm tone, then the beeper. That covers before the first unlock,
  a deleted file and a restore on another phone. `RecordedSoundGuardTest` fails if the engine starts special-casing
  recordings or loses the default-tone fallback; `RecordedSoundInstrumentedTest.aMissingRecordingFailsToOpen` shows the
  open failing on a device.
- **Credential-protected, not device-protected**, like the ring pictures: a voice is personal data. The cost: after a
  restart, before the first unlock, the alarm rings with the built-in tone (and Alarm Health reports that a backup sound
  was used, as for any custom sound that failed). Device-protected storage would let it play then; I chose privacy and
  consistency with `RingPictureStore`, and the ring itself is never at risk. This is an easy switch later if the owner
  prefers it (store under `createDeviceProtectedStorageContext().filesDir`).
- A FileProvider `content://` URI was the other option. It needs a new manifest entry, and a provider that is not
  Direct Boot aware fails before the first unlock in the same way, so it gains nothing.
- The length is in the file name, so the label needs no file read. Only "is it still there?" touches the disk
  (`RecordedSoundStore.isPresent`, off the main thread), checking the path in the URI, the same one the ring opens.

### Quality gate and levelling (`RecordedSoundRules`, pure, JVM-tested)

- Under 2 seconds: "Too short. Record at least 2 seconds."
- The first and last 150 ms are cut before judging and keeping (the taps on Record and Stop), so a click cannot pass for
  sound or set the level.
- Nearly silent: the loudest 50 ms (RMS) below -40 dBFS: "Too quiet. Hold the phone closer and try again."
- Otherwise peak-normalised to 29,000 (about -1 dBFS) with the gain capped at 16x (+24 dB). With that cap, anything
  accepted ends up with its loudest moment at -16 dBFS or louder; a quiet room's hiss is never boosted into the alarm.
- A recording loops like any single custom sound, and the alarm's ramp, floor, Extra Loud and the 40-second escalation
  apply unchanged.
- Encoding reuses `ClipEncoder` (AAC-LC in `.m4a`), which now takes the bit rate and the time limit as parameters
  (defaults unchanged for snore clips); recordings use 64 kbit/s (about 240 kB for 30 s) and a 20 s limit. Written as
  `.tmp`, synced, then renamed.

### The microphone is shared

- `RecordedSoundRules.micRefusal`: no take starts while **any ring session** exists (the silent sunrise glow included)
  or **sleep tracking runs** (`SleepTracker.status` is `Running`). Messages: "You can't record while an alarm is
  ringing." / "...while sleep tracking is on."
- A running take **stops the moment** either starts, and is thrown away ("Stopped because an alarm started ringing.
  Nothing was kept."). The view model only reads `RingSessionStore.session`, collected on `Dispatchers.Main`
  (dispatched), like sleep tracking. A ring also stops the take's playback.
- Foreground only: `ON_STOP` ends a take and keeps nothing; the sheet closing stops the microphone. No service, no new
  foreground-service type. `RecordedSoundGuardTest` pins that only `SoundMonitor` and `MicTake` construct an
  `AudioRecord`, that only the recorder's view model uses `MicTake`, and that the recorder and the clean-up never write
  the ring or reach `RingController`.
- Audio source `MIC`, mono 16-bit at 44.1 kHz (48 or 16 kHz if refused).

### Clean-up (`RecordedSoundJanitor`, rules in `RecordedSoundRules.keepSet` / `toDelete`)

Modelled on `RingPictureJanitor`: started from `WakeNudgeApp` on `Dispatchers.IO`, once at start and then 3 minutes
after the alarms or the settings last changed (longer than any Undo). It keeps every recording used by:

- any alarm (enabled or not, in any group or profile; a duplicate shares the file), including a single custom sound
  kept while another mode is picked, and any playlist entry;
- `AppSettings.defaults.sound` (the default sound for new alarms);
- `AppSettings.timerSound`;
- the alarm of the ring on now (read once, at sweep time).

A recording that was in use and no longer is goes at the next sweep; one never used (a take in an open editor, a
half-written `.tmp`) is kept for a day. A file dated in the future is kept. Locked storage lists nothing, so nothing is
deleted before the first unlock. Any error stops the clean-up, which deletes nothing. The recorder deletes its own
unused takes (Record again, closing the sheet without Use this).

### Backup

Recordings are never in a backup (the manifest's backup rules already exclude every domain, and the in-app backup carries
only the URI). `BackupSanitizer` accepts the URI unchanged (so a restore on the same phone still finds the file), and now
counts a recording in the existing restore warning "N alarms use sound files or ringtones from the old device that may
not exist here. Where one is missing, a built-in tone plays instead." That is the one-line change to
`BackupSanitizer.kt`: without it the restore summary would say nothing about a sound that cannot come along.

## Files

New:
- `domain/extras/RecordedSoundRules.kt`: names, URIs, quality gate, levelling, meter, microphone refusal, clean-up sets.
- `data/extras/RecordedSoundStore.kt`: save (judge, level, encode, rename), discard, `isPresent`, sweep.
- `data/extras/RecordedSoundJanitor.kt`: the clean-up.
- `data/extras/MicTake.kt`: one take from the microphone.
- `ui/edit/SoundRecorderViewModel.kt`, `ui/edit/SoundRecorderSheet.kt`: the sheet.
- `res/values/strings_recorded_sound.xml`.
- Tests: `RecordedSoundRulesTest` (20), `RecordedSoundGuardTest` (4), one test in `BackupManagerTest`, instrumented
  `RecordedSoundInstrumentedTest` (3).

Changed, inside my area: `ui/edit/SoundPicker.kt` (button, labels, missing hint, `allowRecording`).

Changed outside my area (all small and separate):
- `WakeNudgeApp.kt`: one injected field and one guarded start line for the janitor.
- `data/backup/BackupSanitizer.kt`: the restore warning counts recordings (see Backup).
- `ui/edit/EditSections.kt`: `SoundRow` passes `allowRecording = true` (one line; not the repeat block).
- `engine/audio/SoundPreviewer.kt`: `playUri(..., maxMs)` so Play can play a whole 30 s take (default unchanged, 6 s).
  Not the ring engine.
- `engine/sleeptrack/ClipEncoder.kt`: optional `bitRate` and `giveUpMs` parameters, defaults unchanged.
- `AndroidManifest.xml`: comment only (the RECORD_AUDIO comment now names the recorder). No new permission or component.
- `ReleaseReadinessTest.kt`: comments only, which said snoring is the one user of RECORD_AUDIO. No assertion changed.

## How it was tested

- JVM, written first and watched failing (20 of 20 failed against a stub): `RecordedSoundRulesTest` covers names and
  URIs (path climbing, other schemes and folders refused), too short, too quiet (silence, hiss, a quiet tone, clicks at
  both ends), levelling (target, capped gain, never clipping round, trimmed length), the meter, the 30 s limit, the
  microphone refusal, and the janitor's keep set (alarms, duplicates, playlists, defaults, timer, ring on now) and
  delete set (dropped, grace, future dates, `.tmp`).
- `BackupManagerTest`: the restore warning counts a recording (watched failing with the sanitizer change undone).
- `RecordedSoundGuardTest`: source guards listed above.
- `RecordedSoundInstrumentedTest` compiles (`:app:compileDebugAndroidTestKotlin`); **not run** (no phone, as the brief
  says).

## Not verified

- Nothing was run on a phone: the recording itself, the meter, the permission prompt, the sheet at font scale 2.0, 360 dp,
  RTL, TalkBack, dark and AMOLED, and an alarm ringing with a recording (before and after the first unlock).
- The -40 dBFS quiet line and the +24 dB cap are reasoned, not tuned on real voices and phones. A phone whose `MIC` input
  is very quiet could refuse soft speech.
- The thresholds assume `AudioRecord` gives 16-bit samples at full scale; some phones apply gain to `MIC` and some do not.
- Recording while another app holds the microphone (a call, a voice assistant) gives "The microphone can't be used right
  now." or silence; Android decides which.
- An app moved to adopted storage changes its files path, so a stored URI would no longer point at the file: the alarm
  then plays the built-in tone and the label says "Recording missing". Not tried.

## Phone checks (exact steps)

1. Alarms > add an alarm > Sound > One sound > More sounds > **Record my own…**. The sheet shows the privacy line.
2. Tap **Record**: Android asks for the microphone. Allow. Say "Get up, the bus leaves at seven" for about 5 s, watch the
   meter move and the time count, tap **Stop**. Expect "Saving…", then "My recording, 5 s" (give or take a second).
3. Tap **Play**: it plays on the alarm volume, whole. Tap again to stop.
4. Tap **Record again**, tap **Stop** after 1 s: "Too short. Record at least 2 seconds." Record 5 s of silence with the
   phone face down on a bed: "Too quiet. Hold the phone closer and try again."
5. Record a good take, tap **Use this**. The editor row says "My recording, N s". Save. Test the alarm (or set it for 2
   minutes away): it rings with the recording, looping, with the usual ramp and escalation.
6. With the phone unlocked and the app open on the recorder sheet, let an alarm fire (set one for a minute away) and tap
   Record just before: the take stops when it rings, and the sheet says "Stopped because an alarm started ringing.
   Nothing was kept." While it rings, Record says "You can't record while an alarm is ringing."
7. Start sleep tracking (Sleep tab), go back to an alarm's sound picker, tap Record: "You can't record while sleep
   tracking is on." Stop tracking.
8. Restart the phone and do not unlock it; let the recording alarm fire: it must ring with the built-in tone. Then Alarm
   Health should mention a backup sound. After unlocking, the next ring uses the recording.
9. Record a take, close the sheet without Use this: `adb shell run-as com.riyadm.wakenudge ls files/recorded_sounds`
   no longer lists it. Give the alarm another sound and save; about 3 minutes later the old recording is gone. Set a
   recording as the new-alarm default (Settings > New alarm defaults > Sound): it stays after 3 minutes and a restart.
10. Deny the microphone (App info > Permissions), tap Record: the "isn't allowed" text and App settings button appear.
11. Export a backup, delete the alarm's recording file (or restore on another phone): the restore shows the device-sound
   warning; the alarm reads "Recording missing" and rings with the built-in tone.
12. Font scale 2.0, 360 dp width, RTL (pseudo-locale), TalkBack, light, dark and AMOLED on the sheet: all buttons
   reachable and labelled; the meter is silent for TalkBack, the time is read.

## Known limits

- A recording does not play before the first unlock after a restart (built-in tone instead), by choice (see above).
- A take chosen with Use this in an editor that is then left without saving stays on the phone for a day before the
  clean-up deletes it.
- One recording per alarm; there is no list of earlier recordings to pick from, and no trimming or editing.
- Not offered for the timer sound.

## Proposed changelog lines

- Record your own alarm sound: in the sound picker, "Record my own…" records up to 30 seconds, levels it, and refuses a
  take that is too short or too quiet. The recording stays on the phone and is never in a backup; when it cannot be
  played (before the first unlock after a restart, or after a restore on another phone), the built-in tone rings.

## Proposed PRIVACY.md wording (not applied)

Replace the "Microphone" bullet in "The short version" with:

> - **Microphone:** used by sleep tracking only if you switch on "Record snoring" (off by default), and by the alarm
>   sound picker only while you record your own alarm sound. Listening happens on the phone; at most three short snore
>   clips a night are kept, for 7 days, and a recording you make is kept as the alarm's sound until no alarm uses it.
>   See "Sleep tracking and the microphone" below.

Add a row to "What is stored, and where":

> | Alarm sounds you record (up to 30 seconds each, compressed) | So the alarm can play your voice. Kept in the app's private storage, deleted once no alarm, default sound or timer uses it (a take never used is deleted after a day). **Never part of a backup** |

## Proposed docs/PERMISSIONS.md wording (not applied)

Replace the `RECORD_AUDIO` row with:

> | `RECORD_AUDIO` | Sleep tracking's optional "Record snoring" (off by default): the room's sound level and snore detection on the phone, and at most 3 clips of 10 s or less a night, deleted after 7 days. Used only while tracking runs, stopped the moment any ring starts, and not used again that night. Also the sound picker's "Record my own…": only while the recorder is on screen, never while anything rings or sleep tracking runs, stopped the moment a ring starts; no service | When Record snoring is switched on, or on the first tap of Record in the sound recorder; declined, the switch stays off (or the recorder says so and offers App settings). Never otherwise |

and add to the list of guarantees: "`RecordedSoundGuardTest` fails if any code other than sleep tracking's `SoundMonitor`
and the recorder's `MicTake` opens the microphone."
