# Reverb spaces (impulse-response reverb)

Mix > Effects > Reverb has two sources:

- **Built-in**: Cloud Seed's reverb core (Ghost Note Audio, MIT, `cpp/cloudseed/`), driven
  from `DrumFx.cpp` (Room, Studio, Hall, Plate, size, decay). Above 96 kHz it falls back
  to the older 8-line FDN, because Cloud Seed's buffers are sized for 96 kHz.
- **Real space**: convolution with an impulse response (IR), a recording of a real room.
  Size and decay don't apply; Mix, the per-group sends and on/off do. Mix 50% returns
  about as much energy as is sent in, the same as the built-in reverb.

The choice and the space are saved with each kit's FX settings (`revIr`, `irId`), and
re-rendered takes use the same space.

## Engine

- `app/src/main/cpp/ConvReverb.{h,cpp}`: loads a .wav (16/24/32-bit PCM or 32-bit float,
  mono or stereo), resamples it to the engine rate (windowed sinc), trims the silence
  before the first arrival (keeps 1 ms), cuts at 8 s with a 10 ms fade, normalises to
  unit energy. Loading runs on a loader thread; the audio thread picks the new IR up at
  a block boundary and crossfades from the old one over 30 ms. A sample-rate change
  (e.g. direct USB at 96 kHz) makes the loader rebuild the IR; the IR reverb is silent
  until then.
- Convolution: FFTConvolver (`cpp/fftconvolver/`, MIT, vendored unmodified), two-stage
  and zero latency: 128-sample head blocks in the audio callback, 4096-sample tail blocks
  on a helper thread per IR.
- Switching between built-in and real space crossfades over 30 ms.
- Host tests: `app/src/test/cpp/conv_reverb_test.cpp` (run.sh): .wav parsing, resampling,
  FFT result against direct convolution with odd block sizes, background load with
  48-frame blocks, rate change, rapid IR swaps (ASan; also clean under TSan), DrumFx level
  and click-free source switching.
- Measured on the build PC (x86, not the phone): a 4.6 s stereo IR at 48 kHz in 48-frame
  blocks used 0.7% of one core on the audio thread and 1.2% in total; worst block 0.3 ms.

## Packs (checked 2026-12-14)

The catalogue is `IrCatalog.java`; the store UI is `IrStorePanel.java`. Same installer as
the kit store (`KitInstaller`), and the same background downloads (`KitDownloads`, see
[kit-store.md](kit-store.md#downloads-in-the-background-several-at-once)), installed under `files/irs/`. The app downloads from each
author's own server, so it doesn't redistribute the files.

| Pack | Licence | Download |
|---|---|---|
| Chatham Historic Dockyard, Sonic Palimpsest (University of Kent): 17 stereo IRs of real spaces | CC BY 4.0 | Google Drive file linked from https://research.kent.ac.uk/sonic-palimpsest/impulse-responses/ (31,030,065 bytes, SHA-256 8424f999...) |
| Voxengo: 16 of its IRs, **computer-modelled** (Impulse Modeler), not recordings | Free for any use incl. commercial; not for resale; redistribution only unaltered | https://www.voxengo.com/files/impulses/IMreverbs.zip (7,070,884 bytes, SHA-256 712e6bae...) |

RT60s in the labels were measured from the files (Schroeder integration, T20 extrapolated).

Not included yet: OpenAIR (per-IR CC BY, but its server's TLS certificate had expired on
2026-12-14), EchoThief and Samplicity M7 (terms unclear for use in an app).
