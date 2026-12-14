# Drum loops (Loops tab)

The **Loops** tab plays drum grooves through the loaded kit, so they sound like your kit
and go through the kit mixer, effects (reverb, compressor) and master volume. Change kit,
move a fader or try a reverb while a loop plays and you hear it straight away. Loops keep
playing on the other tabs and with the app in the background. Useful for auditioning
kits and effects, and as a backing drummer for guitar or bass practice.

- **Loop one groove**: 27 grooves in rock, pop, funk, hip-hop, blues (12/8), jazz,
  Latin, reggae, country and utility styles (hats only, quarter pulse, silence). Tap a
  groove to switch at the next bar line; tap it again to use its usual tempo.
- **Song form**: sections in order (intro, verse, pre-chorus, chorus, bridge, solo, break,
  outro), each with a bar count and a groove, e.g. verse 8 bars, chorus 4. Templates:
  verse/chorus, pop song, 12-bar blues, jazz head. Repeats, or ends with a final hit.
- **Fills and crashes**: a fill every 2/4/8/16 bars (short, whole bar or mixed), a fill
  leading into each new section, a crash on each new section and after each fill.
- **Tempo** is the click's tempo (one setting for both). **Click along** starts and stops
  the click with the loop; a click that is already running restarts with the loop so they
  stay in step. Notes land on their exact audio frame, so loop and click never drift.
- **Dynamics** makes the loop softer or harder; **Humanise** adds tiny timing and
  velocity changes.
- The Play tab has a **Loop** card (what is playing, Play/Stop), and pads flash as the
  loop hits them.

## Notes and kits

Grooves use the app's internal pad notes (General MIDI drum notes), so each kit's note
map applies. Where a kit has no sample for a note, a close one is used (rim click ->
snare, open hat -> closed, crash 2 -> crash 1, bell -> ride); missing toms or hi-hat
pedal stay silent.

Loop notes are in a recorded take's drums audio, but not in its MIDI events, so a
re-rendered take or MIDI export has only what you played.

## How it works

- `app/src/main/cpp/LoopPlayer.h`: plays a note sequence (beats, notes, velocities) at
  the metronome's tempo. `DrumEngine::renderAudio` hands each note to sfizz with its
  frame offset inside the block. New sequences take over at the next bar line. Host
  test: `app/src/test/cpp/loop_player_test.cpp` (also checks loop notes land on the
  metronome's click frames).
- `Grooves.java`: the grooves and fills as step strings (`X` accent, `x` normal, `o`
  soft, `g` ghost, `-` rest).
- `LoopArranger.java`: builds the sequence for Loop mode or a song form, with fills and
  crashes. Unit tests: `LoopArrangerTest`.
- `LoopsTab.java`, `LoopSettings.java`: the tab, the Play card and saved settings.

## Licence

All grooves and fills were written for this app; no third-party MIDI or loop libraries
are used, so they are under this project's MIT licence.
