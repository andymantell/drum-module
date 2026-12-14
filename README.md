# Drum module (Android prototype)

A small Android app to prove, end to end, that a phone can be the sound module for an
e-drum kit:

```
ATV EXS-5 pads -> xD3 module --5-pin MIDI--> Behringer UMC1820 --USB-C--> Android phone
                                                    ^                         |
                                                    +------ audio out --------+
```

It receives MIDI from a USB MIDI device, plays an SFZ kit with
[sfizz](https://github.com/sfztools/sfizz), outputs audio through
[Oboe](https://github.com/google/oboe) (AAudio, low-latency, exclusive mode), and shows
latency and debug numbers on screen.

This is a prototype. It is meant to answer "does this work and is the latency
acceptable?", not to be a finished drum app.

## What is and isn't verified

Verified (on a Linux build machine, December 2026):

- sfizz (develop branch, commit `f9336e5`) cross-compiles for Android arm64 with NDK r29.
  sfizz's own CI also builds an Android arm64 target. The last tagged release (1.2.3)
  predates this Android support, which is why the build pins a develop commit.
- The whole app builds: `./gradlew assembleRelease` produces a signed arm64 APK
  (`libdrumengine.so`, `liboboe.so`, `libc++_shared.so`).
- sfizz implements the SFZ opcodes needed for drums: velocity layers (`lovel`/`hivel`),
  round robins (`seq_length`/`seq_position`) and random alternates (`lorand`/`hirand`).
  It also converts Windows-style `\` sample paths and falls back to a case-insensitive
  file lookup, which matters on Android because its storage is case-sensitive.

**Not verified** (nobody has run it on hardware yet):

- That the app runs correctly on the Oppo Find X9 Pro. It has not been run on any phone
  or emulator.
- That the UMC1820 works as a USB audio output and USB MIDI input on that phone. Android
  supports USB Audio Class devices in host mode, but I couldn't find a first-hand report
  of a UMC1820 working with Android.
- The actual latency. The app reports estimates (see below); the real number needs a
  measurement.
- Which MIDI note numbers the xD3 sends for each pad. The debug panel shows the last note
  received, so you can check them against the kit's mapping.

## Building

You need either Android Studio or the command line tools, plus **git on your PATH**:
the first build downloads sfizz and its dependencies with git.

Versions the project expects (Android Studio offers to install any that are missing):

- Android SDK platform 36, build tools 36
- NDK `29.0.14206865`
- CMake `3.31.6` (from the SDK manager)
- JDK 17 or newer (Android Studio's bundled JDK is fine)

### Option A: Android Studio

1. File > Open, and pick this folder.
2. Let Gradle sync. The first native build takes a few minutes because it clones sfizz,
   abseil and the other dependencies into `.deps/` (ignored by git).
3. Build > Select Build Variant, and choose **release**. The debug build also works
   (native code is compiled with `-O2` in both).
4. Build > Build App Bundle(s) / APK(s) > Build APK(s).

### Option B: command line

```sh
# Tell Gradle where the SDK is, if ANDROID_HOME isn't set:
echo "sdk.dir=/path/to/Android/sdk" > local.properties

./gradlew assembleRelease
# -> app/build/outputs/apk/release/app-release.apk
```

### Option C: download from GitHub Actions

Every push builds the APK in GitHub Actions (`.github/workflows/build-apk.yml`). Open the
run on GitHub and download the `drum-module-apk` artifact.

### Signing

All builds are signed with `app/prototype.keystore`, a throwaway key committed to the
repo (password `prototype`). That way a build from Android Studio, CI or anywhere else
installs over the previous one. Android refuses to update an app whose signature has
changed: if you see "App not installed" or `INSTALL_FAILED_UPDATE_INCOMPATIBLE`,
uninstall the app first (this deletes imported kits). Don't reuse this key for anything
that gets distributed.

## Installing on the phone (sideloading)

Install the app **before** plugging in the audio interface, because the phone's only
USB-C port will be in use afterwards.

**With adb (recommended):**

1. On the phone, turn on Developer options: Settings > About device, then tap the build
   number 7 times. The exact menu path varies between ColorOS versions.
2. In Settings > System > Developer options, turn on **USB debugging**.
3. Connect the phone to your computer and accept the "Allow USB debugging?" prompt.
4. Run:

   ```sh
   adb install -r app/build/outputs/apk/release/app-release.apk
   ```

   `adb` is in the SDK's `platform-tools` folder.

To reinstall while the UMC1820 is plugged in, use wireless debugging instead
(Developer options > Wireless debugging, then `adb pair` and `adb connect`).

**Without adb:** copy the APK to the phone (cloud drive, USB transfer or similar), open it
in the Files app and allow "Install unknown apps" for that app when asked.

## Getting a test kit

The easiest way: **Kits > Store** downloads and installs free kits for you (AVL, Salamander,
Karoryfer, DrumGizmo and more). See [docs/kit-store.md](docs/kit-store.md) for the sources,
licences and what was checked.

The app loads any `.sfz` file whose samples sit next to it in the same folder tree.
Free kits that use velocity layers and round robins:

- **AVL Drumkits** (Glen MacArthur): <https://www.bandshed.net/avldrumkits/>
- **Salamander Drumkit**: samples from
  <https://download.linuxaudio.org/musical-instrument-libraries/sfz/> (the
  `salamander_drumkit_v1` archive). Its `.sfz` files use `lorand`/`hirand` for up to
  20 alternate samples per velocity layer. A cleaned-up set of `.sfz` files (without
  samples) is at <https://github.com/endolith/Salamander-Drumkit>.
- More free drum kits: <https://sfzinstruments.github.io/drums>

Unzip the kit on the phone or your computer so it is a normal folder containing the
`.sfz` file(s) and the sample folders.

## Using the app

1. Plug the UMC1820 into the phone (directly or through a PD hub), with the xD3's MIDI
   OUT going to the UMC1820's MIDI IN. The UMC1820 has its own power supply, so it doesn't
   draw power from the phone.
2. Open **Drum Module**. On start it:
   - starts audio on the first USB output it finds (or the system default),
   - connects to the first MIDI device that has an output port,
   - reloads the last kit you used.
3. **SFZ kit > Import folder...**: pick the kit's folder. The app copies it into its own
   storage (sfizz needs real file paths, and the Android folder picker only gives
   content URIs). Large kits take a while to copy, but this only happens once.
   Alternatively, push a kit with adb:
   `adb push MyKit /sdcard/Android/data/dev.drummodule.proto/files/kits/`
   and tap **Rescan**.
4. Pick an `.sfz` file in the list and tap **Load**. Audio is muted while it loads.
5. Tap **Test hit** to check the audio path without MIDI (note 38 is a GM snare), then
   play the pads.

### Pad mapping

The xD3's note numbers won't necessarily match the kit's. To fix a pad, hit it, pick
the kit sound it should play in the **Pad mapping** list (labelled with General MIDI
drum names), tap **Preview** to check, then **Map**. Mappings are saved and apply to
incoming notes, note-offs and poly aftertouch (cymbal chokes). Hi-hat open and closed
usually arrive as different note numbers, so map each one while the pedal is in that
position.

### The debug panel

| Line | Meaning |
| --- | --- |
| Audio: AAudio, Exclusive, MMAP yes/no | MMAP + exclusive is Android's lowest-latency path. If it says Shared or MMAP no, latency will be higher. |
| burst / buffer | The hardware burst size and how many bursts are buffered. Use **Buffer (bursts)** to try 1 to 8. Smaller means less latency but more risk of clicks. |
| Output latency (Oboe estimate) | Oboe's estimate of how long a sample written now takes to come out of the output, from the stream's hardware timestamps. |
| Underruns (xruns) | Glitches. If this rises while you play, raise the buffer. |
| Callback CPU load | How much of each audio buffer's time sfizz needs to render. Near 100% means glitches. |
| MIDI wait | Time from Android receiving the MIDI bytes from USB to the audio callback handing the note to sfizz. MIDI is read once per audio buffer, so this is at most about one buffer. |
| Estimated MIDI-in to sound out | MIDI wait + output latency. **It does not include** the xD3's own trigger-to-MIDI time, the 5-pin MIDI wire (about 1 ms per 3-byte note), or the UMC1820's USB MIDI polling. |
| last note / vel / ch, last CC | What the xD3 is sending. Use it to check the note map against the kit, and whether the hi-hat pedal sends CC4. |

### Measuring the real latency

The numbers on screen are estimates. To measure the whole chain, record a stick hit
on a pad and the app's output at the same time, then compare the two onsets. Tick
**Latency click** first: pads then play a 2 ms click instead of the kit, which makes
the onset easy to find in the waveform (no kit needs to be loaded).

- Put a microphone (or the phone's recorder on a second phone) next to the pad and the
  speaker or headphones, hit the pad, and measure the gap between the stick click and
  the drum sound in an audio editor. A common rule of thumb is that around 10 ms or
  less feels immediate to a drummer.
- For comparison, do the same with the xD3's own sounds.

## Drum loops (Loops tab)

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
- Grooves use the app's internal pad notes (General MIDI), so each kit's note map applies.
  Where a kit has no sample for a note, a close one is used (rim click -> snare, open hat
  -> closed, crash 2 -> crash 1, bell -> ride); missing toms or hat pedal stay silent.
- Loop notes are in a recorded take's drums audio, but not in its MIDI events, so a
  re-rendered take or MIDI export has only what you played.

All grooves and fills were written for this app as step patterns
(`app/src/main/java/dev/drummodule/proto/Grooves.java`); no third-party MIDI or
loop libraries are used, so they are under this project's MIT licence.

## USB audio interface (the main output)

A USB audio interface is the app's main audio path. The app drives it from its own driver
instead of through Android's audio stack, because some interfaces are never offered by
Android as an audio device at all (the Behringer UMC1820 on an Oppo Find X9 Pro is one),
and Android's own USB path can add tens of milliseconds.

- Plug the interface in and the app starts using it, including its MIDI input. Android
  offers to open Drum Module for the device; accepting (tick "always") also gives the app
  permission to use it. If the app is launched with the interface already attached and no
  permission yet, the app asks for it.
- While an interface is plugged in, the phone's own speaker is never used, even if the
  interface fails to start. The Audio output card on the Setup page says what is happening
  and offers a Start or Allow button when it needs you.
- Unplug it and the app goes back to phone audio (speaker, headphones or Bluetooth), which
  is there for testing.

Setup > Advanced has the rest:

- **Use a USB audio interface automatically**: untick to choose by hand.
- **Latency**: how much audio is queued ahead of the interface (2, 4, 8 or 16 ms; 4 by
  default). Lower feels tighter. If you hear crackles and "Underruns" in Debug counts up,
  pick the next one up.
- **Rate** and **Outputs**: sample rate, and which pair of the interface's outputs gets
  the stereo mix.
- **Read the interface's MIDI input in the driver**: on by default; notes go straight to
  the synth on the audio thread. The app closes its Android MIDI connection to that
  interface while this is on. Untick to use the MIDI input chosen on the Setup page.
- **Start / Stop / Probe** and the driver's setup log. Probe only reads the descriptors
  and reports which kernel driver holds each interface. Stop pauses automatic use until
  the interface is replugged.
- **Phone audio (Android)**: output and buffer for when no interface is attached.

What it is: a generic USB Audio Class driver (`app/src/main/cpp/usb/`), written against
Linux usbfs, not a UMC1820-specific one. It supports:

- UAC2 and UAC1 devices, high speed and full speed
- 16, 24 and 32-bit integer PCM, any channel count (stereo goes to one chosen pair)
- asynchronous endpoints with an explicit feedback endpoint
- asynchronous endpoints with implicit feedback (it runs the capture stream as the clock
  reference and throws the samples away)
- adaptive and synchronous endpoints

What it doesn't do: recording, UAC3, non-PCM formats, volume/mute controls (a device that
powers up muted stays muted), and per-device quirks (a device that needs a vendor command
before it will stream won't work).

Verification status: the descriptor parser, sample conversion, feedback decoding and the
stream loop are tested against a simulated device (`sh app/src/test/cpp/run.sh`, also run
in CI). On hardware, playback to a Behringer UMC1820 from an Oppo Find X9 Pro has been
confirmed working (2026-12-14). Not yet confirmed on hardware: MIDI read by the driver,
the automatic start on plug-in, and any other interface.

## How it works

- `app/src/main/cpp/DrumEngine.cpp`: owns the Oboe output stream and the sfizz synth.
  In each audio callback it reads any pending MIDI from the USB port with the NDK
  `AMidi` API (non-blocking), passes notes and CCs to sfizz, and renders.
  Kit loading locks the synth; the callback only `try_lock`s it and outputs silence
  while a kit loads, so the audio thread never waits on a lock.
- `app/src/main/cpp/MidiParser.cpp`: a small MIDI byte parser (running status, ignores
  real-time and SysEx).
- `app/src/main/java/.../MainActivity.java`: device pickers, kit import and the debug
  panel. MIDI devices are found and opened with `android.media.midi`, then handed to
  native code.
- sfizz is fetched at configure time by `app/src/main/cpp/CMakeLists.txt` (pinned
  commit). Oboe comes from Google's Maven (`com.google.oboe:oboe`).

## Known limitations

- MIDI events are applied at the start of each audio buffer, so timing jitter is up to
  one buffer (about 2 to 4 ms with typical settings).
- Only the first two output channels (UMC1820 outputs 1 and 2) are used.
- One MIDI input at a time; all MIDI channels are passed to sfizz.
- One pad mapping for all kits (it is not saved per kit yet).
- arm64 only (add `x86_64` to `abiFilters` in `app/build.gradle` for the emulator).
- The APK is signed with a public throwaway key. Fine for sideloading, not for
  distribution.

## Licences

This project is MIT licensed, including the drum-loop grooves and fills (written for this
app). sfizz is BSD-2-Clause. Oboe is Apache 2.0.
