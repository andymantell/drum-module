# Synthesised hi-hat

Long-press the hi-hat pad on Play: the sound picker lists the **synthesised hi-hats**. Each is a hi-hat rebuilt from
measurements of one kit's hi-hat, played instead of the loaded kit's recordings. All eight
store kits have a model. The loaded kit's own
model is listed first, but any kit (imported ones too) can play any model, so a kit
whose hi-hat has few openings can borrow another's. Off by default; saved per kit.

## Why
A sampled hi-hat has a handful of recorded openings. Between them, a kit either
steps (nearest opening) or crossfades two recordings (the hi-hat blend), which is two
hats ringing at once with two decays. The model makes every pedal position one hat,
with its own decay rate, brightness and noisiness.

## How the model is made (offline, `tools/hihat-model/`)
From the kit's hi-hat samples at every recorded opening, soft and hard:
1. **Overtones**: ~1,600 peaks picked from a 2.7 s FFT of the open hat's ring, sorted
   into 32 bands (150 Hz - 22 kHz).
2. **Band levels over time**: each band's energy every 5 ms for 10 s, averaged over the
   takes, for each opening and dynamic.
3. **Noise share**: how much of each band is noise rather than overtones, chosen so the
   model's spectral flatness matches the real hat at that opening (closed hats are mostly
   noise, open ones more tonal).
4. **Stick attack**: each band's level in the first 4 ms of the real hits, minus what
   the ringing body gives there (bands above 2 kHz; `click.py`). Top bands are measured
   with a 5 ms window, lower ones with 21 ms, all centred, so the fast top-end decay
   right after the stick lands isn't smeared (v1 was 7-10 dB too dull in the first 2-6 ms).
These go into one file (`assets/hats/<kit>.hat`, ~1.2 MB, ~300 KB in the APK).

## How it plays (`app/src/main/cpp/SynthHat.cpp`)
- At load, each band's overtones (3 variants, each with its own overtone levels +-3 dB
  and phases, like strikes in different spots) and its noise are rendered once into
  exactly periodic 16-bit loops (2^17 samples). ~180 ms on a desktop; ~34 MB of RAM.
- Every hit varies by about as much as real takes of one opening do (measured on
  Salamander): one of the overtone variants, ~1 dB of tone colour across the bands,
  ~0.8 dB of level, decay length +-10% (up to +-25% open), the attack +-1.5 dB with its
  own tilt.
- A hit takes the pedal (CC4, closed at the calibrated CLOSED FROM, fully open at 0) as
  an opening between closed and open, and blends the two nearest recorded openings' band
  curves in dB (so the decay *rate* lands in between), and the soft/hard curves by
  velocity (soft centred on 33, hard on 97). Each band plays its overtone and noise loops
  through those curves, plus the measured stick attack (band noise under a ~1 ms pulse).
- Level: like the kit's own hi-hat, -15 dB and velocity squared (amp_veltrack 100).
- Into the mixer's hi-hat channel, so hi-hat volume, pan, routing and effects apply.
- A new hit adds to the hat that is ringing (both the synthesised and the hybrid hat).
  The ring keeps old / (old + new) of its power, where old is what it sounds at now and
  new is the hit's own level: a gentle hit on a loud open ring leaves the ring as it is
  and adds its stick sound; a hit as loud as the ring or louder takes over from it, so
  repeated hard hits settle within about 1.5 dB of a single one instead of piling up.
  Up to four hits ring at once (the quietest gives way).
- A hit with the pedal more closed than at the hit before fades the old ring out in
  0.05 s (the plates damp it); the foot chick (pad 44), or a streaming pedal reaching
  closed, does the same. The foot chick itself is still the kit's sample.
- Poly aftertouch on a hi-hat pad is ignored: the ATV xD3 sends it on top and edge
  hits while the hat is closed (Andy, 2026-12-19), and the cymbal choke would cut them.
- On-screen Play pads: the kit's closed, half and open hat notes play it at closed,
  halfway and open.
- Cost: ~0.3% of one desktop core per ringing hit at 48 kHz (four at most).

## Measured results (Salamander, offline prototype)
- Hide one opening, build from the rest, predict it, and compare band levels over time
  with the real takes (mean dB error, lower is better): semi-open 2: 2.5 vs 3.1 for a
  crossfade of its neighbours; semi-open 4: 3.2 vs 3.8; semi-open 6: 2.3 vs 2.9. Real
  takes of one opening differ from each other by 2-4.
- Built from only closed, semi-open 4 and open (like most kits): better than crossfading
  at every hidden opening, by a lot on the closed side (5.5 vs 11.5), but both poor near
  fully open (11-12).
These compare loudness over time per band, not how real it sounds.

## Hybrid
The picker's **Hybrid** choice (each store kit's main program) plays the kit's own recordings
instead of rebuilt overtones and noise, and keeps only the gradation from the model
(`app/src/main/cpp/HybridHat.cpp`, reference `tools/hihat-model/hybrid.py`):
- A hit takes the two recorded openings either side of the pedal position, one take of each
  (soft takes below velocity 66, hard from there, as the kit splits them).
- Both are filtered with a short-time Fourier transform (1024-sample Hann windows every
  256 samples). Each band's gain over time is the model's target level for the exact pedal
  position minus the take's own level (stored in `assets/hats/<kit>.hyb`), limited to +6 and
  -60 dB. The takes are files, so the engine reads ahead and adds no latency.
- The two reshaped takes are mixed by distance (equal power). Where the more closed take
  cannot reach the target (it has died away), the more open one makes up the level.
- Stereo, as recorded. Level: the kit's -15 dB times velocity squared, like the kit.
- Cost: ~0.6% of one desktop core per ringing hat at 48 kHz. Memory: ~45 MB (4 takes per
  opening and dynamic, 16-bit). Loading reads the takes from the kit folder (~0.2 s on the
  build machine).

Measured: the engine and the reference agree to better than -60 dB on real takes
(`tools/hihat-model/check_hybrid.py`). The reshaped hit follows its target to about 1 dB
(8-frame mean), and its noisiness per band matches the real takes (flatness within 0.03),
which was the synthesised hat's weak spot. With only three recorded openings the closed
half is good (2-6 dB off hidden openings) and the open half poor (10-20 dB), so kits with
few openings would gain less. Andy heard a jump into fully open when one take was used per
hit; mixing both neighbours fixed that.
**The other kits** spread the hi-hat over several mic files with their own gains, so the
app does not read their files. Their `.hyb` (version 2) has no takes; it lists each recorded
opening's kit note and pedal value and the velocities to hit. When the hybrid is turned on
or the kit loads, `DrumEngine::setHybridHat` takes the synth lock (the audio thread plays
silence, as during a kit load), sets sfizz to the model's rate and to freewheeling (streamed
samples are read in full), and `HatRecorder.h` plays every opening soft and hard, four hits
each, until each has rung out (80 dB down, 8 s at most). Each take's level is divided by
(velocity/127)^2 and its band levels are measured in the engine exactly as the Python tools
measure them (`HybridHatModel::addRecordedTake`). From there it plays like Salamander's.
Because the gain is target minus the take's own measured level, the kit's mixer and mic
settings at recording time do not change the result much (within the +6 dB limit).

Run on the build machine with the real kits and the same code (`tools/hihat-model/
hybrid_kit.cpp`): Big Rusty records 48 takes (150 s of audio, 29 MB) in 2.6 s; at every
recorded opening the hybrid's hit is within 0.0-1.2 dB in level and 0.2-0.9 dB in band
spectrum of the kit's own hits, on all seven kits. Not run on a phone: the recording time
there, and whether the pause is acceptable at every kit load, are unknown. Unruly's brushes
program has no hybrid (the model is of the sticks hi-hat).

## The other kits (2026-12-20)
Big Rusty, Unruly, Swirly and Virtuosity spread the hi-hat over several mics and files,
so their hits were recorded through sfizz with `tools/hihat-model/render_kit.py` (every
opening, velocity 33 and 97, 5 takes) and measured like Salamander's. Played by the
engine at each recorded opening and compared with the kit's real hits: level within
0.8-2.0 dB (the model is the louder), spectrum within 0.8-2.1 dB mean per band, time to
fall 20 dB mostly 5-20% short. Each `.hat` file now also holds three in-between openings
per recorded pair, blended by decay time instead of level (`warp.py`): against hidden
Salamander openings that was closer in 13 of 14 cases.
Naked Drums, Sam's Sonor and SM Drums followed the same day (fetched with git). Sam's Sonor
and SM Drums have one sample per velocity layer and no round robin, so their takes are hits
at several velocities. Same check: level within 1.1-2.2 dB, spectrum 0.8-1.7 dB, decay time
0-25% short. Both have only three openings with a big gap below fully open (Sonor: half
open rings 1 s, open 7 s; SM: loose 0.8 s, open over 7.6 s), so their in-between positions
rest on the time blend alone. The exact commands per kit: `tools/hihat-model/KITS.md`.

## Limitations
- Mono. Drum loops and re-rendered takes use the kit's samples.
- The noise share is fixed per hit; in a real open hat the noise dies away faster than the
  overtones, so long open rings are a little noisier than real.
- The plate-collision "slosh" is not modelled: no measurable difference showed in tests.
- The ATV xD3 sends the pedal only with hits, so the hat can't change while it rings.
