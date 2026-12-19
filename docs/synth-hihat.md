# Synthesised hi-hat

Long-press the hi-hat pad on Play: the sound picker's **Synthesised hi-hat** tick box plays a hi-hat rebuilt from measurements
of the loaded kit's own hi-hat, instead of the kit's recordings. Shown only for kits
with a model (Salamander so far). Off by default; saved per kit.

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
- A new hit hands over from the ringing one (0.15 s, or 0.05 s when the pedal closed
  since); the foot chick (pad 44), or a streaming pedal reaching closed, damps the ring
  in 0.05 s. The foot chick itself is still the kit's sample.
- Poly aftertouch on a hi-hat pad is ignored: the ATV xD3 sends it on top and edge
  hits while the hat is closed (Andy, 2026-12-19), and the cymbal choke would cut them.
- On-screen Play pads: the kit's closed, half and open hat notes play it at closed,
  halfway and open.
- Cost: ~0.3% of one desktop core per ringing hat at 48 kHz (two at most).

## Measured results (Salamander, offline prototype)
- Hide one opening, build from the rest, predict it, and compare band levels over time
  with the real takes (mean dB error, lower is better): semi-open 2: 2.5 vs 3.1 for a
  crossfade of its neighbours; semi-open 4: 3.2 vs 3.8; semi-open 6: 2.3 vs 2.9. Real
  takes of one opening differ from each other by 2-4.
- Built from only closed, semi-open 4 and open (like most kits): better than crossfading
  at every hidden opening, by a lot on the closed side (5.5 vs 11.5), but both poor near
  fully open (11-12).
These compare loudness over time per band, not how real it sounds.

## Limitations
- Mono. Drum loops and re-rendered takes use the kit's samples.
- The noise share is fixed per hit; in a real open hat the noise dies away faster than the
  overtones, so long open rings are a little noisier than real.
- The plate-collision "slosh" is not modelled: no measurable difference showed in tests.
- The ATV xD3 sends the pedal only with hits, so the hat can't change while it rings.
