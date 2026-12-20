# Synthesised hi-hat models

Each `.hat` file is a hi-hat model measured from one kit's hi-hat samples by
[tools/hihat-model](../../../../../tools/hihat-model/README.md), and played by
`app/src/main/cpp/SynthHat.cpp`. They contain measurements only (overtone frequencies
and levels, each band's level over time, how much of each band is noise), no audio.

| File | Measured from | Licence |
|---|---|---|
| `salamander.hat` | Salamander Drumkit hi-hat, overhead mics, 9 openings x soft/hard (Alexander Holm, [archive.org](https://archive.org/details/SalamanderDrumkit)) | CC BY-SA 3.0, as the kit (a derivative of it) |
| `salamander.hyb` | The same Salamander hi-hat: target curves and each take's own band levels for the hybrid hi-hat (`HybridHat.cpp`, `tools/hihat-model/export_hybrid.py`). The audio itself is read from the installed kit | CC BY-SA 3.0, as the kit |
| `big-rusty.hat` | Big Rusty Drums 1.100, e-kit program, 6 openings (Karoryfer Samples) | CC0 1.0, as the kit |
| `unruly.hat` | Unruly Drums 1.100, sticks e-kit program, 6 openings (Karoryfer Samples) | CC0 1.0, as the kit |
| `swirly.hat` | Swirly Drums 1.104, full kit, 6 openings (Karoryfer Samples) | CC0 1.0, as the kit |
| `virtuosity.hat` | Virtuosity Drums 0.925, full kit with the pedal hi-hat keymap, 4 openings (Versilian Studios, Karoryfer Samples) | CC0 1.0, as the kit |
| `naked.hat` | Naked Drums GM program, 4 openings (Wilkinson Audio, SFZ by kinwie) | CC BY 4.0, as the kit: credit Wilkinson Audio |
| `sams-sonor.hat` | Sam's Sonor, 3 openings (Sam Greene, SFZ by kinwie) | CC BY-SA 4.0, as the kit (a derivative of it) |
| `sm-drums.hat` | SM Drums kit program, 3 openings (Scott McLean, Tod Stillwell, Suleiman Ali; SFZ by D. Smolken) | Free; the authors name no licence |

Each kit also has a `.hyb` file for the hybrid hi-hat, under the same licence as its
`.hat`: the same level-over-time curves in absolute units, plus (Salamander) each take's
own band levels, or (the others) the notes, pedal values and velocities the app plays
to record the kit's hi-hat itself.

The exact commands for each file: [tools/hihat-model/KITS.md](../../../../../tools/hihat-model/KITS.md).

The multi-mic kits were measured from hits played through sfizz (the app's
SFZ engine) with `tools/hihat-model/render_kit.py`, so the model has the mic mix the
kit plays with. Each file also stores three in-between openings per recorded pair,
blended by decay time (`tools/hihat-model/warp.py`).
