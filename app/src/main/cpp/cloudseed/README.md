Cloud Seed core by Ghost Note Audio (Valdemar Erlingsson), MIT licence (LICENSE),
from https://github.com/GhostNoteAudio/CloudSeedCore at commit
deb21ded9eb7dad9b3ff94ce1ba96a963716594e. Used by DrumFx as the built-in reverb.

Drum module patches (each marked "drum module patch" in the code):
- compat.h: build glue for clang/gcc (upstream targets MSVC: strcpy_s, std::sinf, ...),
  BUFFER_SIZE / MAX_STR_SIZE, and CLOUDSEED_MAX_SR.
- Delay buffers sized for CLOUDSEED_MAX_SR (96 kHz) instead of 192 kHz: about 25 MB
  per stereo reverb instead of 67 MB. DrumFx caps the line size so delays stay inside,
  and uses its own reverb above 96 kHz.
- Seed buffers are only regenerated when a seed actually changes, so parameter and
  sample-rate changes on the audio thread don't allocate.
Programs.h, PluginProcessor.cpp and the Visual Studio files are not included.
