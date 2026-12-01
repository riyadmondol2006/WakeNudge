# Turn on the light (wake-up mission)

A twelfth wake-up mission: to stop the alarm, make the room bright and keep it bright for a few seconds. The phone's
ambient light sensor (`Sensor.TYPE_LIGHT`) has to read the level's target for the level's hold time, without a break.

## What was built

- **`MissionType.LIGHT`**, appended after `FOCUS_TAP` so stored missions keep their meaning. Count is always 1 (the level
  sets how bright and how long). Missions are stored as JSON in `missionsJson`: no database change.
- **`missions/light/LightGate.kt`**: the whole mission without Android. `LightGoal` holds the three levels; `LightGate`
  takes readings and ticks and says the phase (waiting, measuring, dark, bright, done), the target, the hold progress,
  the seconds left, the share of the target for a screen reader, when to ask the sensor again, and when it counts as dead.
  It saves and restores across a rotation.
- **`missions/light/LightMission.kt`**: the screen. A 220 dp wavy ring fills with light, a bulb in it lights up in the
  tertiary colours when bright enough, the reading shows as "45 of 80 lux" under it, and below that the status ("Too
  dark", "Bright enough. Keep it bright for 2 more seconds.") with a wavy bar for the hold. Haptic tick when it gets
  bright, confirm when done.
- **Wiring**: `MissionInfo` (title, description, icon, note, the light-sensor support check, the reason when it is
  missing, picker position after Math), `MissionHost` (dispatch, and a light-specific reason when the backup mission
  stands in for a silent sensor), the alarm editor (no count stepper for this mission; under the level chips a line
  saying what each level asks for), `BackupSanitizer` (a restored light mission always has count 1).
- **Strings** in `res/values/strings_light_mission.xml`, all named `mission_light_*`.

## Levels

Typical readings: a dark bedroom under 10 lux, a room with its light on roughly 100 to 500 lux, a phone held up to a
lamp well over 1,000.

| Level  | Floor (from a dark room) | Hold | Cap    | In words                                   |
|--------|--------------------------|------|--------|--------------------------------------------|
| Easy   | 30 lux                   | 2 s  | 250 lux | a bedside lamp is enough                  |
| Medium | 80 lux                   | 3 s  | 400 lux | a room light, or a lamp held close        |
| Hard   | 150 lux                  | 5 s  | 600 lux | the main light of the room                |

## Decisions

- **Relative to the starting light.** The starting light is the brightest reading of the first second after the mission
  opens (the brightest, so a phone picked up from face down in a lit room does not count as a dark start). The target is
  twice that, never below the level's floor and never above its cap: `target = clamp(2 × start, floor, cap)`. So a dark
  room needs the floor; a room already lit at 120 lux needs 240 lux on Medium (another light, or the screen held up to
  one); a genuinely bright room (start at or above half the cap) passes after the hold, because the cap is the most
  asked for. Every cap is reached by holding the screen towards any lamp or window, so a lit room never traps anyone.
- **Hold, with a margin for shadows.** Coming into the light needs the full target. While bright, the light may dip to
  75 % of the target (a hand, a head over the phone) without ending the hold; below that the hold starts over.
- **Time only while on screen.** Hold time and sensor silence count only while the mission is resumed, from ticks every
  100 ms, each step capped at 1 s, as `SensorLiveness` does for the other sensor missions.
- **A steady room is not a dead sensor.** Light sensors report only when the light changes, so a pitch-dark room can be
  silent for minutes. After 2 s without a reading the listener is registered again, which makes a working sensor report
  its current value (Android sends an on-change sensor's last value to a new listener). Only after 6 s with no reading at
  all, asked again twice, does the sensor count as dead: during a ring the backup mission then takes over
  (`FallbackReason.SENSOR_SILENT`, short backup length, the reason saying the light sensor isn't reporting). In a preview
  a notice says so and Skip stays available. Nonsense readings (negative, NaN, infinite) are ignored and do not keep a
  dead sensor alive.
- **No light sensor.** `MissionInfo.isSupported` checks for `TYPE_LIGHT`: the picker shows the mission greyed with "This
  phone has no light sensor, so this mission cannot be used here." An alarm that has it anyway (a restored backup) gets
  the backup mission at ring time through the existing `MissionGate` path (`FallbackReason.UNSUPPORTED`), and the
  tonight check and the save check report it as missing hardware through `MissionProbe`, like the other missions.
- **Not timed, not physical.** It stays offered with "I can't do timed or physical missions": holding a light on is not a
  race, and the phone is not moved with the body. It is not in the Mixed rotation that the levels add to an alarm with no
  mission, because that rotation must need nothing a phone may lack.
- **Picker note**: "Works best when the switch is away from your bed. A lamp you can reach from bed makes it easy."
- **Screen readers.** The meter is described as "Light meter: 40 percent of what is needed", in steps of ten, and is not
  a live region. The status line is a polite live region: it is announced when the state changes and once a second while
  the hold counts down, never per reading. The instruction switches once to the lit-room hint when the start was lit.
- **Wake-up activity.** A change in light of at least 5 lux and 20 % counts as interaction (it calms an escalating alarm
  through the caller's rate limit), as do getting bright and finishing; sensor noise does not.

## Limits

- **Can be done from bed** with a lamp in reach; the picker note says so. Pointing the phone's own torch at a nearby
  surface, or a bright screen held face to face with another one, can also raise the reading.
- **Lux readings differ between phones.** The values are typical, not calibrated; a phone with a sensor that reads low
  may need the screen held nearer the light, which the lit-room hint and the cap allow for.
- **A sensor that never sends a first value** after re-registration on some vendor build would fall back to the backup
  mission after 6 s even in a working dark room. That direction is safe (a backup chain, never a free pass or a trap).
- **Rotation** keeps the starting light and the hold, but the hold only carries on once a reading after the rotation says
  the room is still bright.

## Tests

- `LightGateTest` (21 JVM tests, written first and seen failing against a stub, 17 of 21 failing): level values and their
  order, target from a dark and a lit start and the cap, the measuring second, the brightest-reading start, passing after
  the hold, a steady lit room with no further readings, the shadow margin and the restart, screen-off time, long tick
  gaps, a never-reporting sensor, probing keeping a working sensor alive, a sensor dying mid-mission, nonsense readings,
  done staying done, notable change vs noise, spoken percent steps, seconds left, save and restore (bright and dark after,
  done, garbled).
- `MissionInfoTest`: the light mission is offered with "no timed or physical", needs no permission and no setup, has a
  note and its own missing-sensor reason, and is neither physical nor timed.
- `BackupSanitizerTest`: a restored light mission keeps its level and always has count 1.
- `RingTrapTest` already runs every `MissionType` through every level and restart count, so it now covers the light
  mission too; `MissionPickerTest` checks it is in the picker once.

## Not verified

No phone was used. Not checked on a real device:

- real lux values at each level in a dark bedroom, with a bedside lamp, with a ceiling light;
- that re-registering the listener makes the sensor report again on real hardware (the probe), and that a steady dark
  room does not fall back;
- TalkBack announcements, font scale 2.0, 360 dp width, right-to-left, light, dark and AMOLED on the mission screen and
  the editor line;
- the backup mission on a phone without a light sensor (most phones have one; an emulator without the sensor would show
  it).

## Proposed changelog lines

```
### Added
- **Turn on the light**, a new wake-up mission: make the room bright and keep it bright for a few seconds. Easy asks for
  about 30 lux for 2 seconds (a bedside lamp), Medium about 80 lux for 3 seconds (a room light), Hard about 150 lux for 5
  seconds (the main light). A room that is already lit when the mission opens must get twice as bright. A phone without
  a light sensor is not offered it, and if its light sensor stops answering, the backup mission takes over
```
