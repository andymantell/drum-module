# Setup > Hi-hat pedal

A live picture of the hi-hat pedal, a guided calibration, and foot chick / splash
handling. Code: `HiHatPanel`, `HiHatPedalView`, `HiHatSettings`; engine:
`DrumEngine::setHiHatPedal`, `setFootSplash`, `hiHatState`, `kitPedalZones`.

## What the page does

- **Graphic.** Top bar: the raw value the module sends on the pedal CC, laid out
  from the open stop (left) to the closed stop (right), with draggable OPEN and
  CLOSED stops. Bottom bar: CC4 as the kit hears it (0 open, 127 closed), split into
  the sounds the loaded kit plays along the travel: the kit's own `locc4`/`hicc4`
  zones on the open hi-hat note, and, where the pad mapping has a hi-hat split, the
  closed note from the CLOSED FROM marker up. Kits that name a half-open hi-hat
  (`KitCatalog.Kit.withHalfOpenHat`, so far only SM Drums' loose hat) also show a
  "Half open" band from half of CLOSED FROM up to CLOSED FROM. The marker is draggable; a dashed
  line on the top bar shows where that point is on the pedal. A red needle follows
  the pedal through both bars. Recent hi-hat hits show as dots at the CC4 they were
  played at (orange = closed).
- **Calibration (4 steps).** 1) Rock the pedal fully open and closed: the app
  watches every CC and picks the one with the widest range (any CC number, either
  direction). 2) Foot off: that value is the open stop. 3) Pedal held fully down: that
  value is the closed stop. Both stops are read with the pedal held still; before
  1.8.14 the closed stop was the far end of the range seen in step 1, which the screen
  samples a few times a second, and on the xD3 that came out backwards (2026-12-19).
  Readings less than 16 apart are refused. 4) Press to where the cymbals just meet
  and tap Next: that becomes CLOSED FROM (or Skip). A reading under 10% closed (CC4 13)
  is refused: it means the foot wasn't down yet, and taking it made every hit but a
  fully open one play closed (seen on the xD3: CLOSED FROM 1). A refused Next says why
  under the step. "Open and closed are backwards: flip" swaps the two stops. The xD3
  sends the pedal on CC1 and only with hi-hat hits, not as the pedal moves (from
  1.8.15 every step asks for a hit, and steps 2 to 4 won't move on without one).
- **Curve.** Linear, Stays open longer (t²), Closes sooner (1 − (1 − t)²).
- **Foot.** Lists every foot note (pads mapped to app note 44) with velocity and
  pedal position, so you can see whether the module sends anything for a splash.
  Chick volume is set in Velocity check (per-pad scaling on the foot note).
  The optional app-made splash (open hat when CC4 closed and reopened within a window)
  was removed from the page on 2026-12-20 at Andy's request: it needs a pedal CC that
  streams as the pedal moves, and the xD3 only sends it with hits. The engine code
  (`setFootSplash`) is left in place, always off.

## Engine

- `setHiHatPedal(cc, lut[128], closedFrom)`: CC `cc` becomes CC4 through `lut`
  (raw → CC4) instead of the CC map; any other CC mapped to CC4 is dropped while it
  is on. `closedFrom` replaces the old fixed split point (64) and applies whether
  calibrated or not.
- `setHiHatHalfNote(kitNote)`: for kits with separate tight / loose / open keys and
  no CC4 openness (SM Drums), every hi-hat split plays this note from
  `closedFrom / 2` up to `closedFrom`, so the pedal gives three sounds, not two.
  Turned off (-1) for other kits and once the player swaps the hi-hat's open or
  closed sound.
- `setHiHatXfade(on)`: hi-hat blend (`HatBlend.h`, Setup > Hi-hat pedal > Blend, on
  by default). On each hit on a split pad the engine builds the kit's ladder of
  openings from sfizz's regions: the CC4 zones of the open key (sample regions only,
  each played at its middle CC4 value and placed at that fraction of CLOSED FROM), or,
  for kits without zones, open key at 0, half-open key (`setHiHatHalfNote`) at half of
  CLOSED FROM, then the closed key at CLOSED FROM. It plays the two points either side
  of the pedal with equal-power gains (skipping one under -26 dB), each voice's share
  set by scaling its regions' `amplitude` for that one note-on. The kit's `off_by` and
  `note_polyphony` on those keys are lifted for the same moment so the two voices don't
  choke each other, and the engine fades the last hit instead (0.15 s, 0.05 s when the
  hat closed since). CC4 goes back to the pedal's value afterwards. Off: one sample per
  hit, as `mapNote` picks it.
- 1.8.19: blend off now plays the nearest opening on the same ladder, so every opening
  is reachable either way (before, off used `mapNote`: with CLOSED FROM 71, Big Rusty's
  loose and closed zones above 71 could never play). `mapNote` is only the fallback
  when the kit has fewer than two openings. Setup > Hi-hat pedal draws the ladder
  (`NativeEngine.hiHatLadder`, one band per opening, named from sample file names:
  "ht_qo" -> quarter open, "hh_34" -> three-quarter open, "SemiOpen3" -> semi-open 3).
- `setHiHatAltCc(cc, highIsOpen)`: a kit's second openness controller. Salamander keeps
  seven semi-open hats on its closed key 42, chosen by CC64 (high = open), and layers its
  closed hat (no CC64 range) under them. The ladder is then open 46 -> semi-open 7..1 on
  42 -> closed 42; each semi-open plays alone (the closed layer is silenced for that
  note-on). The pedal also drives CC64 continuously and any CC the module sends on 64 is
  dropped. Checked in sfizz with stand-in samples, and the real sample lengths confirm
  the direction (semiOpen1 rings 1 s, semiOpen7 6 s).
  When the zoned key is on the open side (a player's swap of Salamander's 42 and 46), the ladder is semi-open 7..1 on that key (squeezed into 0-85% of
  CLOSED FROM) and then the other key, closed, at CLOSED FROM. A swap that only repeats
  the kit's default doesn't count as a swap.
- Level matching (1.8.20): each opening is moved to the middle level of the ladder,
  from the kit's own `volume`/`amplitude` on the regions that play at that velocity
  (at most 12 dB). Only Salamander differs among the store kits: its open hat is set
  -5 / -7 / -12 dB by velocity against -13 for the semi-opens and -15 closed, although
  the samples peak within 1.5 dB of each other, so its open hat was up to 8 dB louder.
- CC smoothing on hi-hat hits: Big Rusty and Unruly smooth their CC4 level
  (`amplitude_smoothcc4=150`). With a module that sends the pedal only with each hit
  (the xD3), an open hit right after a closed one started at the closed level and
  swelled for 150 ms (about 15 dB quiet at the start, measured in sfizz). Every hi-hat
  hit now jumps sfizz's CC smoothers to the current values first
  (`HatBlend::settleCcSmoothing`).
- Checked with sfizz f9336e5 on the build machine, stand-in samples, CLOSED FROM 100:
  Big Rusty, Unruly and Swirly step open → half → quarter → loose/sizzling → closed →
  tight with two neighbours mixed in between; Virtuosity and Naked through their 3
  zones then the closed key; SM Drums open 46 → loose 44 → tight 42; Sam's Sonor open
  46 → half 56 → closed 42. Not yet heard with real samples.
- The hit log packs CC4 at the hit into bits 24-30 (`hitsSince`).
- `kitPedalZones(kitNote)`: the CC4 ranges of the kit's attack regions on that key,
  read from sfizz at load (`pedalZonesByKey`). sfizz stores `hicc N` just below
  (N + 1) / 127.

## Research (2026-12-14)

- ATV publishes no MIDI implementation for the xD3, so the pedal CC number and
  direction are unknown; the calibration finds both. The xD3 has HH Closed Adjust
  (close point; raise it until the hat sounds fully closed) and Pedal HH Sens
  (foot-close and foot-splash volume); firmware v1.3 recommended for the hi-hat.
  Source: aDrums, "ATV Product Focus: Hi-Hat",
  https://www.adrums.global/post/atv-product-focus-hi-hat
- Inside xD3 kit files the hi-hat bow/edge use four openness bands split at CC-like
  values 60 / 95 / 126 / 127 (half, slight, loose, close), and the foot tone has a
  foot-splash band (63) and a foot-close band (127)
  (andymantell/ATV-EXS-5-kit-spec SPEC.md §8.3). So the module itself works on
  0 = open .. 127 = closed internally; whether MIDI out matches is unconfirmed.
- Roland TD-30: the pedal CC is selectable (CC1, 2, 4, 11, 16-19), values 0-127;
  foot close/splash notes come from the hi-hat note map (44 pedal hi-hat by
  default). Source: TD-30 MIDI Implementation,
  https://static.roland.com/assets/media/pdf/TD-30_MIDI_Imple_e01.pdf
- MegaDrum's pedal settings (calibration low/high, auto levels, reverse, curves,
  open/closed thresholds on a 0 open .. 127 closed scale, chick delay, splash by
  press speed) were the model for this page:
  https://azdrums.github.io/megadrum/hihat-pedal-settings
- Alesis Nitro Ultimate XL sends pedal movement as aftertouch (docs/midi-presets.md);
  not handled by this page.

## Not verified

Nothing here has run on a phone or with the xD3 / aD-H14 yet. The graphic and
page layout are checked with the Robolectric screenshot test (18-20) only; the
app-made splash timing and the kit zone reading have not been tried with real kits.
