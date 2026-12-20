# Hi-hat model tools

Python scripts that measure a kit's hi-hat samples and write the app's
synthesised hi-hat model (`app/src/main/assets/hats/<kit>.hat`, see
[docs/synth-hihat.md](../../docs/synth-hihat.md)). Written for Salamander's hi-hat;
another kit needs `common.py`'s `LEVELS` and `files()` pointed at its samples
(openings from closed to open, `P`/`F` = soft/hard takes).

Needs Python 3 with numpy, scipy and soundfile.

```sh
export HH_SAMPLES=/path/to/salamander/OH   # the kit's hi-hat WAVs
export HH_WORK=/tmp/hh                     # scratch folder
python noisecal.py   # noise share per band and opening -> $HH_WORK/noiseq.pkl
python export.py ../../app/src/main/assets/hats/salamander.hat   # also writes $HH_WORK/cal.pkl
python loo2.py       # optional: hide one opening, predict it, compare with a crossfade
python loo3.py       # optional: the same, from only closed / half / open
python demos.py OUT  # optional: sweep and groove WAVs, model vs sample crossfade
```

`synth.py` is the reference engine (numpy) the app's `SynthHat.cpp` follows;
`build.py` does the measuring, `tonal.py` the noisiness measure.

## Hybrid (offline reference)

`hybrid.py` plays the nearest real recording at or above the pedal's openness and
reshapes it in the 32 bands over time, so each band follows the model's curve for
the exact pedal position. `warp.py` blends two openings' curves by decay time
instead of by level, which holds up much better when recordings are far apart.
`python hybrid_demos.py OUTDIR` renders sweep and groove files next to the synth
model and the crossfade.

The app's version is `app/src/main/cpp/HybridHat.cpp`. `export_hybrid.py <out.hyb> OH/`
writes its file (target curves and each take's band levels; the second argument is the
takes' folder inside the kit). `check_hybrid.py` compares the engine (built from
`hybrid_render.cpp`) with the reference maths on the real takes.

## Other kits

For a kit whose hi-hat is one folder of WAVs per opening, point `HH_SAMPLES` at it and
name the openings with `HH_LEVELS` (closed first). For a multi-mic kit, record it as the
app plays it first (needs sfizz's `sfizz_render`, built from the commit in
`app/src/main/cpp/CMakeLists.txt`, patched to write 32-bit float):

    python render_kit.py <sfizz_render> <kit.sfz> <takes dir> Tight:42:127 Closed:46:115 ... Open:46:12
    HH_WORK=<scratch> HH_SAMPLES=<takes dir> HH_LEVELS=Tight,Closed,...,Open python noisecal.py
    HH_WORK=<scratch> HH_SAMPLES=<takes dir> HH_LEVELS=... HH_GAIN_DB=15 python export.py <kit>.hat

Each argument is opening:key:CC4. Then add the file to `KitCatalog.HAT_MODELS`.
