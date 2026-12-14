#!/bin/sh
# Builds sfizz f9336e5 for the host (once, into $SFIZZ_HOST, default
# /tmp/sfizz-host) and runs the tests that need a real sfizz: round robins
# and random alternates, and per-pad output routing and tuning.
set -e
cd "$(dirname "$0")"
ROOT=$(cd ../../../.. && pwd)
S="$ROOT/.deps/sfizz-f9336e5"
B="${SFIZZ_HOST:-/tmp/sfizz-host}"
if [ ! -f "$B/library/lib/libsfizz.a" ]; then
    cmake -S "$S" -B "$B" -DCMAKE_BUILD_TYPE=Release -DSFIZZ_JACK=OFF -DSFIZZ_RENDER=OFF -DSFIZZ_SHARED=OFF \
        -DSFIZZ_LV2=OFF -DSFIZZ_VST=OFF -DSFIZZ_AU=OFF -DSFIZZ_TESTS=OFF -DSFIZZ_BENCHMARKS=OFF \
        -DSFIZZ_DEMOS=OFF -DSFIZZ_DEVTOOLS=OFF
    cmake --build "$B" -j"$(nproc)"
fi
SRC=../../main/cpp
INC="-I$SRC -I$S/src -I$S/src/sfizz"
for d in "$B"/_deps/*-src "$S"/external/*; do INC="$INC -I$d -I$d/include -I$d/src"; done
LIBS=$(find "$B" -name '*.a' | tr '\n' ' ')
APP="$SRC/SfzGroupRouting.cpp $SRC/KitMixer.cpp $SRC/DrumFx.cpp $SRC/ConvReverb.cpp $SRC/fftconvolver/*.cpp \
    $SRC/cloudseed/Parameters.cpp $SRC/cloudseed/DSP/Biquad.cpp $SRC/cloudseed/DSP/RandomBuffer.cpp"
OUT="${TMPDIR:-/tmp}"
for t in sfz_round_robin_test sfz_group_routing_test; do
    # -DNDEBUG to match the Release build of sfizz.
    ${CXX:-c++} -std=c++17 -O1 -DNDEBUG $INC $t.cpp $APP -o "$OUT/$t" \
        -Wl,--start-group $LIBS -Wl,--end-group -lpthread -ldl
    "$OUT/$t"
done
