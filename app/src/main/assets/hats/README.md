# Synthesised hi-hat models

Each `.hat` file is a hi-hat model measured from one kit's hi-hat samples by
[tools/hihat-model](../../../../../tools/hihat-model/README.md), and played by
`app/src/main/cpp/SynthHat.cpp`. They contain measurements only (overtone frequencies
and levels, each band's level over time, how much of each band is noise), no audio.

| File | Measured from | Licence |
|---|---|---|
| `salamander.hat` | Salamander Drumkit hi-hat, overhead mics, 9 openings x soft/hard (Alexander Holm, [archive.org](https://archive.org/details/SalamanderDrumkit)) | CC BY-SA 3.0, as the kit (a derivative of it) |
