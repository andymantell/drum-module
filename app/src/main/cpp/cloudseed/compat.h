// Drum module: build glue for the vendored Cloud Seed core (see README.md).
// The upstream code targets MSVC; these make it build with clang/gcc.
#pragma once
#include <cmath>
#include <math.h>
#include <cstdlib>
#include <cstring>
#ifndef strcpy_s
#define strcpy_s(dst, n, src) strncpy((dst), (src), (n))
#endif
namespace std { using ::sinf; using ::sqrtf; using ::expf; using ::cosf; using ::powf; using ::log10f; using ::fabsf; using ::tanf; }
// Largest block Cloud Seed processes in one go (ReverbController splits bigger ones).
#ifndef BUFFER_SIZE
#define BUFFER_SIZE 1024
#endif
#ifndef MAX_STR_SIZE
#define MAX_STR_SIZE 32
#endif
// Delay buffers are sized for this sample rate (upstream: 192 kHz, ~67 MB per
// stereo reverb). DrumFx only runs Cloud Seed at or below it.
#ifndef CLOUDSEED_MAX_SR
#define CLOUDSEED_MAX_SR 96000
#endif
