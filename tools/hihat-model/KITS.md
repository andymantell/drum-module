# How each kit's hi-hat model was made

Everything needed to rebuild the files in `app/src/main/assets/hats/`. Last run 2026-12-20.

## Setup (once)

    python -m venv venv && venv/bin/pip install numpy scipy soundfile

For every kit except Salamander, hits are recorded through sfizz, the app's SFZ engine:

    git clone https://github.com/sfztools/sfizz.git && cd sfizz
    git checkout f9336e5570d0e7c090904ebcceea1add9a49126b      # the commit in app/src/main/cpp/CMakeLists.txt
    git submodule update --init --recursive
    # write 32-bit float instead of 16-bit (soft hits' tails drown in 16-bit steps):
    sed -i 's/outputFormat.format = DR_WAVE_FORMAT_PCM;/outputFormat.format = DR_WAVE_FORMAT_IEEE_FLOAT;/;
            s/outputFormat.bitsPerSample = 16;/outputFormat.bitsPerSample = 32;/;
            s/drwav_write_pcm_frames(&outputFile, blockSize, interleavedPcm.data())/drwav_write_pcm_frames(\&outputFile, blockSize, interleavedBuffer.data())/' clients/sfizz_render.cpp
    cmake -S . -B build -G Ninja -DCMAKE_BUILD_TYPE=Release -DSFIZZ_RENDER=ON -DSFIZZ_JACK=OFF -DSFIZZ_TESTS=OFF \
          -DSFIZZ_SHARED=OFF -DSFIZZ_DEMOS=OFF -DSFIZZ_DEVTOOLS=OFF -DSFIZZ_BENCHMARKS=OFF
    ninja -C build          # gives build/library/bin/sfizz_render  ($R below)

## Per kit

Each kit is three commands. `$K` is the unpacked kit, `$T` a folder for its takes, `$W` a
scratch folder (one per kit). Run from `tools/hihat-model`.

    python render_kit.py $R <program.sfz> $T <openings>           # not for Salamander
    HH_WORK=$W HH_SAMPLES=$T HH_LEVELS=<names> python noisecal.py
    HH_WORK=$W HH_SAMPLES=$T HH_LEVELS=<names> HH_GAIN_DB=<gain> python export.py ../../app/src/main/assets/hats/<id>.hat

`render_kit.py` plays each opening 5 times at velocity 33 (soft) and 97 (hard) unless
`HH_SOFT` / `HH_HARD` are given. It holds each note until just before the next hit, sends the
pedal 0.35 s before the hit, and drops takes that sfizz cut short (file not streamed in time).
Run one kit at a time; in parallel more takes get cut.

| id | Source (checked) | Program played | Openings (name:key:CC4, closed first) | Env | Gain |
|---|---|---|---|---|---|
| `salamander` | archive.org `salamanderDrumkit.tar.bz2`, SHA-256 `34e746ec...e3f5` | none: `HH_SAMPLES=$K/OH` (the kit's own WAVs, one folder) | `HH_LEVELS` default (Closed, SemiOpen1-7, Open) | | 0 |
| `big-rusty` | GitHub release `Big_Rusty_Drums_1100.zip`, SHA-256 `d4a9990a...8744` | `Programs/01-full-ekit.sfz` (a copy of `Programs/ekit/01-full.sfz`, as the app installs it) | `Tight:42:127 Closed:46:115 Loose:46:90 Quarter:46:64 Half:46:38 Open:46:12` | | 15 |
| `unruly` | GitHub release `Unruly_Drums_1100.zip`, SHA-256 `8d8d8075...1f90` | `Programs/01-kit-sticks-ekit.sfz` (copy of `Programs/ekit/01-kit-sticks.sfz`) | same as Big Rusty | | 15 |
| `swirly` | GitHub release `Swirly.Drums_1104.zip`, SHA-256 `dbeb1ad0...36c3` | `Programs/Full_kit.sfz`, unedited (keyboard pedal direction, 127 = open) | `Tight:42:10 Closed:46:13 Sizzling:46:39 Quarter:46:64 Half:46:90 Open:46:115` | | 15 |
| `virtuosity` | GitHub release `Virtuosity_Drums_v0.925.zip`, SHA-256 `c6c5d0fe...963a` | `Programs/02-full-kit-ekit.sfz`: a copy of `02-full-kit.sfz` with `keymaps/keymap.sfz` replaced by `keymaps/hihat_on_pedal/keymap.sfz`; and in `mappings/{kickmic,snaremic,oh}_all.sfz` the `note_polyphony=0` above the `hh_silences_map` include changed to 16 (as the app does) | `Closed:42:20 Half:46:20 ThreeQuarter:46:64 Open:46:110` | | 15 |
| `naked` | `git fetch --depth 1` of `sfzinstruments/WilkinsonAudio.NakedDrums` at `407732a5` | `Wilkinson Audio/Naked Drums/User/Naked Drums GM.sfz` | `Tight:42:- Closed:54:- Half:56:- Open:46:-` | | 15 |
| `sams-sonor` | `sfzinstruments/SamsSonor` at `ef3e3205` | `SamsSonor.sfz` | `Closed:42:- Half:56:- Open:46:-` | `HH_SOFT=40,50,70,75 HH_HARD=92,99,104,110,117` (one sample per velocity layer, no round robin) | 15 |
| `sm-drums` | `sfzinstruments/SMDrums` at `32cfbff5` | `Programs/SM_Drums_kit.sfz` | `Tight:42:- Loose:44:- Open:46:-` | `HH_SOFT=28,33,38,43 HH_HARD=90,97,104,111,118` (same reason) | 15 |

Gain 15 cancels the -15 dB the app's hat plays at (Salamander's own hi-hat groups are at
-15 dB; recorded takes are already at playing level). `HH_LEVELS` is the opening names from
the table, comma separated. The full SHA-256 values and commits are in `KitCatalog.java`.

Salamander's hybrid file: `HH_WORK=$W HH_SAMPLES=$K/OH python export_hybrid.py ../../app/src/main/assets/hats/salamander.hyb OH/`

## Hybrid files (`.hyb`)

    HH_WORK=$W HH_SAMPLES=$T HH_LEVELS=<names> HH_RECORD="<key:cc4 ...>" [HH_SOFT=.. HH_HARD=..] python export_hybrid.py ../../app/src/main/assets/hats/<id>.hyb

`HH_RECORD` is what the app plays to record the kit's hi-hat itself, so it uses the kit
**as the app installs it** (pedal 127 = closed), one `key:cc4` per opening, closed first:

| id | HH_RECORD | Velocities |
|---|---|---|
| `big-rusty`, `unruly` | `42:127 46:115 46:90 46:64 46:38 46:12` | default (33 x4, 97 x4) |
| `swirly` (installed with the pedal flipped) | `42:115 46:115 46:90 46:64 46:39 46:13` | default |
| `virtuosity` (installed with the pedal flipped) | `42:127 46:106 46:64 46:20` | default |
| `naked` | `42:- 54:- 56:- 46:-` | default |
| `sams-sonor` | `42:- 56:- 46:-` | `HH_SOFT=40,50,70,75 HH_HARD=92,99,104,110` |
| `sm-drums` | `42:- 44:- 46:-` | `HH_SOFT=28,33,38,43 HH_HARD=90,97,104,111` |

To try one on the build machine as the app would run it, build `hybrid_kit.cpp` against the
host sfizz and give it the installed form of the kit (for Swirly and Virtuosity that means
applying the pedal flips in `KitCatalog.java` to the keymap files first):

    hybrid_kit <id>.hyb <kit.sfz> out.raw groove
    hybrid_kit <id>.hyb <kit.sfz> out.raw hit <openness 0..1> <velocity> <seconds>

## After building

- Add a new kit to `KitCatalog.HAT_MODELS` and give it `.withSynthHat("<id>")`.
- `sh app/src/test/cpp/run.sh` (the synth hat test loads every model).
- Check a model against its kit: play each recorded opening through `SynthHat` and compare
  level, band spectrum and time to fall 20 dB with the takes. On 2026-12-20 all eight were
  within 0.8-2.2 dB in level (model the louder), 0.8-2.1 dB in spectrum, and 0-25% short in
  decay time. Results per kit: `docs/synth-hihat.md`.

## Things that went wrong on the way

- sfizz's renderer writes 16-bit: soft hits' tails become a constant noise floor. Patch above.
- A pedal message 50 ms before the hit cut some Karoryfer hits short (sfizz smooths the
  controller, and the kits' pedal mute groups fired late). 0.35 s before is safe.
- Virtuosity's half-open and three-quarter hats were cut to 0.6 s until the
  `note_polyphony=0` edit (sfizz reads 0 as 1; the "silence" regions killed the hit).
- GitHub's `codeload` zip downloads were refused from the build machine; `git fetch` of the
  same commit works.
