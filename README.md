# Drum Module

An Android app that turns a phone into the sound module for an electronic drum kit.
Your kit's module sends MIDI, the app plays a sampled SFZ drum kit and sends the
sound out through a USB audio interface.

```
pads -> your e-drum module --MIDI--> USB audio interface <--USB-C--> Android phone
                                            |
                                            +--> headphones / monitors
```

It started as a way to replace the sounds of one ATV EXS-5 kit with better,
multi-sampled ones, and it is still a hobby project tested on that one kit. It is
not on the Play Store. Version 1.8.4 is the current build on `main`.

**Status, in one line:** direct USB audio and YouTube play-along have been confirmed
on one real setup (below). Most other features are built and covered by automated
tests, but have **not** yet been tried on real hardware. See
[What has been verified](#what-has-been-verified) before relying on anything.

## Known working hardware

Each row is a setup someone has actually run, with what they confirmed and what they
didn't. If you try the app, please [add your setup](#report-your-hardware), whether
it worked or not.

| Kit and module | MIDI connection | Audio interface | Phone | App build | Confirmed working | Not confirmed / didn't work | Date |
|---|---|---|---|---|---|---|---|
| ATV EXS-5 with ATV xD3 module | xD3 5-pin MIDI OUT into the interface's MIDI IN | Behringer UMC1820, straight into the phone's USB-C port | Oppo Find X9 Pro, Android 17 | 0.5.1 | Audio out through the app's direct USB driver; YouTube playing in the background and mixed into the drum output (play-along capture) | MIDI read by the direct USB driver (did not work in that test; a fix landed afterwards and has not been retested). Everything added since 0.5.1, including the 1.8.4 build on `main`. | 2026-12-14 |

Notes on this row:

- On this phone Android itself does not offer the UMC1820 as an audio output (its
  MIDI port does show up). That is why the app has its own USB audio driver.
- MIDI from the xD3 through Android's normal MIDI API did reach an early build of the
  app on 2026-12-13.

## Features

Status key: **HW** = confirmed on the hardware above, **Tests** = checked by
automated tests or on a computer only, not yet on a phone with a kit.

| Feature | What it does | Status |
|---|---|---|
| SFZ playback | Plays SFZ kits with [sfizz](https://github.com/sfztools/sfizz): velocity layers, round robins, random alternates, hi-hat pedal (CC4) zones | Tests |
| Direct USB audio | Its own USB Audio Class driver (UAC1 and UAC2) talks to the interface directly, bypassing Android's audio stack. Starts when you plug the interface in. Phone speaker/headphones are only a fallback for testing. | HW (playback); auto-start on plug-in not confirmed |
| MIDI input | From a USB MIDI device, or read by the USB driver from the audio interface's own MIDI port (default when the interface is in use) | See the hardware table |
| Module presets and pad mapping | Built-in note maps for Roland, Alesis, Yamaha, Simmons, EFNOTE, Millenium and ATV modules ([sources](docs/midi-presets.md)), a "Learn my module" wizard, and hit-a-pad-then-pick-a-sound mapping | Tests. The ATV xD3 preset is unconfirmed because ATV publishes no MIDI map. |
| Kit store | Kits > Store downloads and installs free kits, with per-kit note maps so they play correctly from an e-kit ([details](docs/kit-store.md)). Several kits (and reverb spaces) can download at once; downloads keep going with the app in the background, show progress in a notification, and retry a dropped connection by themselves. The store keeps 8 kits that sound best from an e-kit (the four AVL kits and MuldjordKit were dropped in 1.8.19 for having only two hi-hat openings). Each store kit's card and installed row show how many hi-hat openings it recorded (for example "Hi-hat: 6 openings (tight, closed, loose, quarter, half, open)"). Kits > Paid links to paid kits that ship with SFZ files. You can also import any SFZ kit folder. | Tests (install and load checked on a computer). Background downloads not yet retested on the Oppo. |
| Swap a pad's sound | Long-press a pad on Play to pick which of the loaded kit's sounds it plays (another of SM Drums' four crashes, a different snare, the other ride). Tap a sound to hear it; if another pad had it, the two swap. Snare, hi-hat, floor tom and ride let you pick each articulation (head, rim, cross-stick; closed, open; bow, bell). Saved per kit, and used by the MIDI pads, loops and mixer. | Tests (screenshot renders with SM Drums' real sample names) |
| Velocity check | Setup > Velocity: hit soft to hard, see how your module's velocities fit the kit's layers, and scale them | Tests |
| Hi-hat pedal | Setup > Hi-hat pedal: live pedal graphic, calibration (won't take a closed point with the pedal still open; one tap flips a backwards calibration), closed point, curve ([details](docs/hihat-pedal.md)) | Tests |
| Hi-hat blend | Each hi-hat hit mixes the kit's two recorded openings either side of the pedal position (say two-thirds of the way from loose to open: mostly open, some loose), so the hat changes smoothly instead of stepping. Works on the fly with any kit, store or imported: pedal zones for kits that have them, separate tight / half / open keys for the rest, and Salamander's seven semi-open hats (driven from the pedal on its CC64). Every opening the kit recorded is spread along the pedal, and Setup > Hi-hat pedal shows them as bands. A hit fades out the one before. Openings are level-matched where a kit's own settings make one much louder (Salamander's open hat). Switched off, each hit plays the nearest opening ([details](docs/hihat-pedal.md)). Also stops Big Rusty and Unruly open hits coming in quiet right after a closed one, on modules that send the pedal with each hit | Checked in sfizz on the build machine with 7 store kits (stand-in samples); not yet played on the xD3 |
| Hybrid hi-hat | Long-press the hi-hat pad on Play > Hybrid (every store kit's main program, saved per kit, off by default): plays the kit's own hi-hat recordings, but reshapes each hit in 32 frequency bands over time so it follows the model's curve for the exact pedal position. The two recorded openings either side of the pedal are both reshaped to the same target and mixed by distance, so the stick attack, shimmer, stereo and take-to-take differences are real and only the gradation is modelled. A hit on a hat that is already ringing adds to it, as on the synthesised hat. Salamander's recordings are read from its folder; for the other kits the app plays the loaded kit's hi-hat through its engine and records it when the hybrid is turned on or the kit loads (a few seconds, with the kit silent) ([details](docs/synth-hihat.md#hybrid)) | Host tests on the build machine (decay follows the model, untouched pass-through, choke, 44.1/48 kHz, WAV reading); the engine matches the offline reference to better than -60 dB on Salamander's real recordings; the recording path, run on the build machine with the real kits, gives hits within about 0.5 dB of each kit's own at every recorded opening; offline renders listened to by Andy ("all sounding good"); not yet played on the Oppo/xD3 |
| Synthesised hi-hat | Long-press the hi-hat pad on Play > choose a synthesised hi-hat (saved per kit, off by default): plays a hi-hat rebuilt from measurements of a kit's hi-hat instead of the loaded kit's recordings, so every pedal position is its own hat with its own decay, from tight to fully open, rather than a mix of two recordings. Hit strength blends the soft and hard measurements, and every hit varies a little, as real hits do. A hit on a hat that is already ringing adds to it (a gentle hit leaves the ring at its level and adds its stick sound; closing the pedal damps it). The foot chick still plays the kit's sample and stops the ring. All eight store kits have been measured; any kit, imported ones too, can play any of the eight, so a kit with a weak hi-hat can borrow another's ([details](docs/synth-hihat.md); measuring another kit: [tools/hihat-model](tools/hihat-model/README.md)) | Host tests on the build machine (openness, velocity, choke, 44.1/48 kHz); each model played by the engine matches its kit's real hits to about 1 dB in level and spectrum at every recorded opening; Salamander's played on the Oppo/xD3 by Andy ("pretty good"); the other seven and the borrowing not yet played on hardware |
| Cymbal choke | Grabbing a cymbal (poly aftertouch) stops it ringing; ignored on the hi-hat, where the xD3 sends it on closed hits ([details](docs/cymbal-choke.md)) | Tests |
| Mix | Per-pad volume, pan, tuning, mute and solo, and a compressor on each pad; master volume; send individual pads, the click or the play-along to separate interface outputs | Tests |
| Compression | FX tab: drum-bus compressor with Mix (parallel compression) and a low-cut on its detector, an output limiter, and presets (Natural, Punchy rock, Tight studio, Parallel smash, Live room) that set the bus and per-pad compressors from your kit's measured level | Tests |
| Reverb | FX tab: built-in reverb based on [Cloud Seed](https://github.com/GhostNoteAudio/CloudSeedCore) (Room, Studio, Hall, Plate) with per-group sends (kick, snare, toms, cymbals), or **Real space**: convolution with impulse responses of real rooms, downloaded from an in-app store ([details](docs/reverb-spaces.md)) | Tests (CPU measured on a PC only) |
| Drum loops | Loops tab: 27 grooves (rock, pop, funk, hip-hop, 12/8 blues, jazz, Latin, reggae, country) played through the loaded kit, mixer and effects, at the click's tempo and in step with it; keeps playing on other tabs and in the background. Song forms (verse 8 bars, chorus 4, ...) with fills and crashes ([details](docs/drum-loops.md)) | Tests |
| Metronome | Click tab: tempo, time signatures, three synthesised click sounds, count-in | Tests |
| Play-along: other apps | Captures audio from apps such as YouTube and mixes it into the output, so it reaches your headphones along with the drums | HW |
| Play-along: files | Load a song or video file; slow down (0.5x to 1.25x), A-B loop, count-in | Tests |
| Record takes | Records drums, click and track separately; play back, re-render through another kit, export as WAV, FLAC or MIDI, and share | Tests |
| Latency readouts | Setup > Advanced > Debug shows the output path, buffer, underruns, CPU load and an estimated MIDI-in to sound-out time | Tests |
| Tablet landscape | On screens at least 720 dp wide in landscape, the Play tab puts the kit on the left, sized to the screen height, with the other Play cards in a scrolling side panel. Tablets follow the device rotation; phones stay portrait. | Tests (screenshot renders at 1280x800 and 800x1280 dp) |

## What has been verified

Being exact matters here, because this is tested on one setup by one person.

**On real hardware** (ATV xD3 -> UMC1820 -> Oppo Find X9 Pro, 2026-12-13 and 14):

- The app installs and runs on the phone.
- Direct USB audio output to the UMC1820.
- YouTube play-along capture, with the app keeping the drums running in the background.
- MIDI from the xD3 through Android's MIDI API (early build, 2026-12-13).

**Not yet on real hardware:** MIDI read by the direct USB driver, auto-start on
plug-in, multi-channel outputs, the kit store downloads on a phone, velocity check,
hi-hat pedal, synthesised hi-hat (seven of the eight models, and borrowing), hybrid hi-hat, cymbal choke, pad sound swaps, mixer, effects, metronome, drum loops, file play-along,
recording, any other interface, module or phone, any tablet (the tablet layout), the
reverb and compressor CPU cost on a phone, and the real end-to-end latency.

**Automatically tested** (in CI on every pull request): the USB driver's descriptor
parsing, sample formats, feedback handling and stream loop against a simulated
device, and the native engine parts (effects, mixer, metronome, drum loop player, file player, synthesised and hybrid hi-hat, takes,
FLAC encoder, kit routing) with host tests in `app/src/test/cpp/`. The Java side has
Robolectric tests, including screenshot tests.

## Install

There are no published releases yet. Two ways to get an APK:

- **Download from GitHub Actions.** Every push to `main` and every pull request
  builds a release APK. Open the [Actions tab](https://github.com/andymantell/drum-module/actions/workflows/build-apk.yml),
  pick a green run and download the `drum-module-apk` artifact (you need to be signed
  in to GitHub; it is a zip containing `app-release.apk`).
- **Build it yourself** (see [Building](#building)).

The app needs Android 10 (API 29) or newer on a 64-bit ARM phone.

### Sideloading

Install the app **before** plugging in the audio interface: most phones have only one
USB-C port.

- **With adb:** turn on Developer options (tap the build number 7 times in About
  phone), turn on USB debugging, connect the phone and run
  `adb install -r app-release.apk`. To reinstall while the interface is plugged in,
  use wireless debugging (`adb pair`, then `adb connect`).
- **Without adb:** copy the APK to the phone, open it in a file manager and allow
  "Install unknown apps" when asked.

All builds are signed with `app/prototype.keystore`, a throwaway key committed to
this repository (password `prototype`), so any build installs over any other. If
Android says "App not installed", uninstall the old app first. Uninstalling deletes
your installed kits and takes.

## First run

1. Connect your module's MIDI out to the interface's MIDI in (or plug a USB MIDI
   module into the phone), and the interface into the phone. Some interfaces, like the
   UMC1820, have their own power supply; others may need a powered hub.
2. Open Drum Module. Android asks whether to open it for the USB device: allow it
   (tick "always"). The Setup page shows what the audio output is doing.
3. Kits > Store: install a kit, or import an SFZ kit folder.
4. Setup > Pad mapping: pick your module's preset, or run Learn my module. Then use
   Setup > Velocity and Setup > Hi-hat pedal to tune.
5. Play. If you hear crackles and the underrun count under Setup > Advanced > Debug goes up, raise
   Latency in Setup > Advanced.

On Oppo/ColorOS phones, allow background activity for the app (Settings > Apps >
App management > Drum Module > Battery usage) so it keeps playing behind YouTube.

## Building

Needs Android Studio or the Android command line tools, and **git on your PATH**
(the first native build clones sfizz and its dependencies into `.deps/`).

- Android SDK platform 36, build tools 36
- NDK `29.0.14206865`
- CMake `3.31.6` (from the SDK manager)
- JDK 17 or newer

```sh
echo "sdk.dir=/path/to/Android/sdk" > local.properties   # if ANDROID_HOME isn't set
./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

In Android Studio: open the folder, let Gradle sync, choose the `release` variant and
build the APK. The first build takes a few minutes.

Tests:

```sh
sh app/src/test/cpp/run.sh      # native host tests (needs a C++17 compiler)
./gradlew testDebugUnitTest     # Java/Robolectric tests
```

## How it works

- **Audio engine** (`app/src/main/cpp/DrumEngine.cpp`): owns the sfizz synth and
  renders each audio block: drums (pads and drum-loop notes) -> kit mixer -> effects -> metronome -> play-along ->
  master volume. MIDI is applied at the start of each block. Kit loading never blocks
  the audio thread (it outputs silence while a kit loads).
- **USB driver** (`app/src/main/cpp/usb/`): a generic USB Audio Class driver written
  against Linux usbfs (no libusb). Android grants the app the device; the driver claims
  the audio interfaces and streams isochronous packets itself. It handles UAC1/UAC2,
  16/24/32-bit PCM, asynchronous endpoints with explicit or implicit feedback, and
  adaptive/synchronous endpoints. It does not do UAC3, recording from the interface,
  hardware volume controls, or device-specific quirks.
- **Fallback output**: [Oboe](https://github.com/google/oboe) (AAudio) when no
  interface is attached.
- **Play-along capture**: a foreground service uses Android's AudioPlaybackCapture
  to take other apps' audio and mix it after the drum effects.
- **UI** (`app/src/main/java/dev/drummodule/proto/`): plain Android views in Java,
  no AndroidX. Tabs: Play, Kits, Mix, Loops, Click, Setup.

## Limitations

- Tested on one phone, one interface and one module.
- arm64 only; Android 10 or newer.
- Timing: MIDI is applied once per audio block, so jitter is up to one block.
- The app's latency readout is an estimate. It does not include the module's own
  trigger-to-MIDI time or 5-pin MIDI transmission. Nobody has measured the real
  end-to-end latency yet.
- The USB driver only covers class-compliant interfaces with no special setup needs.
- Tablets: only the Play tab has a landscape layout. Kits, Mix, Loops, Click and Setup
  use the phone layout stretched to the full width.
- One pad mapping is shared by all kits (store kits add their own note maps on top).
- Play-along capture only works for apps that allow it (YouTube does on the tested
  phone; apps that block capture stay silent).
- Big kits (several GB) need the space and take a while to download and load.
- The synthesised and hybrid hi-hats play from the pads only: drum loops and re-rendered takes
  use the kit's hi-hat samples. The synthesised one is mono (the mixer's hi-hat pan places it).
  The hybrid keeps 10-45 MB of hi-hat recordings in memory while it is on, and for every
  kit but Salamander it records them each time the kit loads (2.6 s for Big Rusty on the
  build machine; not timed on a phone). Imported kits have no hybrid.
- Signed with a public throwaway key: fine for sideloading, not for distribution.

## Contributing and feedback

Reports from other kits, modules, interfaces and phones are the most useful thing
right now, including setups that don't work.

### Report your hardware

Open a [hardware report](https://github.com/andymantell/drum-module/issues/new?template=hardware-report.yml).
The form asks for your kit, module, interface, phone, app build, and what worked and
what didn't. Reports are added to the table above (you can also open a pull request
adding a row yourself, linking your report). Only list what you actually tried.

Useful extras: the text from Setup > Advanced > Probe and Start, and the Debug
lines from the same page, especially for an interface that doesn't start.

### Report a bug or suggest a feature

- [Bug report](https://github.com/andymantell/drum-module/issues/new?template=bug-report.yml)
- [Feature request](https://github.com/andymantell/drum-module/issues/new?template=feature-request.yml)

### Suggest a kit or a module preset

- Kits for the store must be free to download and allow redistribution or linking,
  with a stated licence. The checklist for adding one is in
  [docs/kit-store.md](docs/kit-store.md#adding-a-kit-to-the-store).
- Module presets need a source: the manufacturer's published MIDI note map, or a
  Learn my module result from a real module. See [docs/midi-presets.md](docs/midi-presets.md).

### Code

See [CONTRIBUTING.md](CONTRIBUTING.md). In short: branch from `main`, keep pull
requests focused, run the tests above, and say in the description what you tested on
real hardware and what you didn't.

## Licences and credits

This project is under the [MIT licence](LICENSE).

Third-party code:

- [sfizz](https://github.com/sfztools/sfizz) (BSD 2-Clause), built from source at a
  pinned commit, along with the libraries it bundles; see its repository for their
  licences.
- [Oboe](https://github.com/google/oboe) (Apache 2.0).
- [Apache Commons Compress](https://commons.apache.org/proper/commons-compress/)
  (Apache 2.0), to unpack `.tar.bz2` kits.
- [Cloud Seed](https://github.com/GhostNoteAudio/CloudSeedCore) by Ghost Note Audio
  (MIT), the built-in reverb, vendored with small patches in
  [app/src/main/cpp/cloudseed/](app/src/main/cpp/cloudseed/README.md).
- [FFTConvolver](https://github.com/HiFi-LoFi/FFTConvolver) by HiFi-LoFi (MIT),
  for the real-space reverb.
- Drum-loop grooves and fills: written for this app as step patterns
  ([Grooves.java](app/src/main/java/dev/drummodule/proto/Grooves.java)); no third-party
  MIDI or loop libraries, so they are under this project's MIT licence.
- Fonts: Archivo and IBM Plex Mono (SIL Open Font License, copies in
  [docs/licenses/](docs/licenses/)).

Drum kits are **not** part of this repository. The kit store downloads them from their
authors' own sites or repositories when you ask it to, and each store card shows the
author, licence and a link to the source. The kits and their licences:

| Kit | Author / source | Licence |
|---|---|---|
| Salamander Drumkit | Alexander Holm, via archive.org | CC BY-SA 3.0 |
| Big Rusty, Swirly and Unruly Drums | Karoryfer Samples, via [sfzinstruments](https://github.com/sfzinstruments) | CC0 1.0 |
| Naked Drums | Wilkinson Audio, SFZ by kinwie, via sfzinstruments | CC BY 4.0 |
| Sam's Sonor | Sam Greene, SFZ by kinwie, via sfzinstruments | CC BY-SA 4.0 |
| Virtuosity Drums | Versilian Studios and Karoryfer Samples, via sfzinstruments | CC0 1.0 |
| SM Drums | Scott McLean, Tod Stillwell, Suleiman Ali; SFZ by D. Smolken; via sfzinstruments | Free; the authors name no licence, sfzinstruments lists it as public domain |

Full details, download sizes and what was checked: [docs/kit-store.md](docs/kit-store.md).

The synthesised hi-hats' model data **is** in the repository
([app/src/main/assets/hats](app/src/main/assets/hats/README.md)): measurements
(overtone frequencies, band levels over time, noise share) taken from each kit's
hi-hat, with no audio from the kits. `salamander.hat` and `salamander.hyb` (each kit's `.hyb` holds the hybrid's curves,
under the same terms as its `.hat`) come from the Salamander
Drumkit by Alexander Holm, so they are derivatives of that kit and are under
**CC BY-SA 3.0**, not MIT. `big-rusty.hat`, `unruly.hat` and `swirly.hat` (Karoryfer
Samples) and `virtuosity.hat` (Versilian Studios and Karoryfer Samples) come from
CC0 kits. `naked.hat` comes from Naked Drums (Wilkinson Audio, **CC BY 4.0**),
`sams-sonor.hat` from Sam's Sonor (Sam Greene, **CC BY-SA 4.0**, so it is under that
licence too) and `sm-drums.hat` from SM Drums (Scott McLean, Tod Stillwell, Suleiman
Ali; free, no licence named).

Reverb impulse responses are not part of the repository either. FX > Real space
downloads them on request:

| Pack | Author / source | Licence |
|---|---|---|
| Chatham Historic Dockyard (17 real spaces) | Sonic Palimpsest project, [University of Kent](https://research.kent.ac.uk/sonic-palimpsest/impulse-responses/) | CC BY 4.0 |
| Voxengo (16 computer-modelled spaces, not recordings) | Aleksey Vaneev, [voxengo.com](https://www.voxengo.com/impulses/) | Free, distributed unaltered |

Details and attribution: [docs/reverb-spaces.md](docs/reverb-spaces.md).
Kits > Paid only links to the seller (Drumdrops); the app does not download or
redistribute paid kits.

The ATV, Roland, Alesis, Yamaha and other names are trademarks of their owners and
are used only to describe compatibility. This project is not affiliated with any of
them.
