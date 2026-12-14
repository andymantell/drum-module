# Cymbal choke

Grabbing a cymbal after hitting it should stop it ringing. E-kit modules send this as
**polyphonic aftertouch** (MIDI status `0xAn`) on the cymbal's note:

- **ATV xD3 / aD5**: one poly aftertouch message, value **48**, when the cymbal is
  grabbed, and nothing afterwards. ATV documents no MIDI implementation; this is what
  aD5 and xD3 owners read in Superior Drummer's MIDI analyser
  ([Toontrack forum, 2019](https://www.toontrack.com/forums/topic/atv-sd3-preset-cymbal-choke/)).
  SD3 ignored it until 3.1.5 because it needed a value of at least 65.
- **Roland**: 127 on grab, 0 on release.

## What the app does

`DrumEngine::handleMidi` passes poly aftertouch to sfizz as before (for kits whose SFZ
uses `*polyaft` opcodes), then calls `chokeCymbal`. sfizz itself does nothing with
aftertouch unless the kit asks for it, and none of the store kits do, so the engine:

1. Ignores value 0 (Roland's "let go").
2. Maps the pad note through the module preset and the kit's note map (`mapNote`), so it
   chokes the kit note that pad actually plays.
3. Adds the kit notes of every pad in the same **choke group**. Presets map a cymbal's bow
   and edge to one internal note (crash 49, crash 2 57, ride 51), so the only group is the
   ride: 51 and the bell 53 (`MainActivity.chokeGroup`, sent with
   `NativeEngine.setChokeGroup`).
4. `CymbalChoke.cpp` (sfizz internals) releases every sounding voice started by those kit
   notes with a 0.1 s release. It borrows the region's `off_mode=time` / `off_time` for the
   one call and puts them back, so a kit's own `off_by` behaviour is unchanged.

The Setup > Debug readout shows `Cymbal choke (poly aftertouch): N received, last pad
note X -> kit Y, value V, faded N voice(s)`.

Checked on Linux with sfizz f9336e5 (one-shot regions): after a choke the voice is down
about 40 dB within 30 ms, other notes keep playing, and the region's off mode is restored.

Not verified: an xD3 sending it into the app on the Oppo; which note the xD3 sends the
aftertouch on for an edge-zone grab (the pad map covers either).
