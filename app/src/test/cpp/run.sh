#!/bin/sh
# Builds and runs the native host tests (USB audio driver, capture mixer,
# metronome, drum FX) on the build machine (Linux).
set -e
cd "$(dirname "$0")"
SRC=../../main/cpp
# DrumFx's impulse-response reverb and the vendored FFT convolver.
CONV="$SRC/ConvReverb.cpp $SRC/fftconvolver/AudioFFT.cpp $SRC/fftconvolver/FFTConvolver.cpp $SRC/fftconvolver/TwoStageFFTConvolver.cpp $SRC/fftconvolver/Utilities.cpp -fno-sanitize=nonnull-attribute"
# The built-in reverb (Cloud Seed, vendored).
CONV="$CONV $SRC/cloudseed/Parameters.cpp $SRC/cloudseed/DSP/Biquad.cpp $SRC/cloudseed/DSP/RandomBuffer.cpp"
# (FFTConvolver calls memset(nullptr, 0, 0) on empty buffers: harmless, but UBSan reports it.)
OUT="${TMPDIR:-/tmp}"
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC/usb" \
    usb_driver_test.cpp "$SRC/usb/UacDescriptors.cpp" "$SRC/usb/UsbAudioDriver.cpp" -o "$OUT/usb_driver_test" -lpthread
"$OUT/usb_driver_test"

# Playback-capture mixer (header-only).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    capture_mixer_test.cpp -o "$OUT/capture_mixer_test"
"$OUT/capture_mixer_test"

# Metronome.
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC" \
    metronome_test.cpp "$SRC/Metronome.cpp" -o "$OUT/metronome_test" -lpthread
"$OUT/metronome_test"

# Drum-bus FX (compressor + reverb).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    drum_fx_test.cpp "$SRC/DrumFx.cpp" $CONV -o "$OUT/drum_fx_test" -lpthread
"$OUT/drum_fx_test"

# Impulse-response reverb (convolution, IR loading, resampling).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    conv_reverb_test.cpp "$SRC/DrumFx.cpp" $CONV -o "$OUT/conv_reverb_test" -lpthread
"$OUT/conv_reverb_test"

# Kit mixer (per-pad levels and output routing).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    kit_mixer_test.cpp "$SRC/KitMixer.cpp" "$SRC/DrumFx.cpp" $CONV -o "$OUT/kit_mixer_test" -lpthread
"$OUT/kit_mixer_test"

# Recording takes: recorder, player, export (WAV/FLAC/MIDI). The FLAC checks
# decode with ffmpeg when it is installed.
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    flac_test.cpp "$SRC/take/FlacEncoder.cpp" -o "$OUT/flac_test"
"$OUT/flac_test"
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    take_test.cpp "$SRC/take/TakeRecorder.cpp" "$SRC/take/TakePlayer.cpp" "$SRC/take/TakeFiles.cpp" \
    "$SRC/take/FlacEncoder.cpp" -o "$OUT/take_test" -lpthread
"$OUT/take_test"

# Song-file player (play-along from files).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    file_player_test.cpp "$SRC/FilePlayer.cpp" -o "$OUT/file_player_test" -lpthread
"$OUT/file_player_test"

# Synthesised hi-hat (model loading, openness, velocity, choke, rates).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    synth_hat_test.cpp "$SRC/SynthHat.cpp" "$SRC/fftconvolver/AudioFFT.cpp" -o "$OUT/synth_hat_test"
"$OUT/synth_hat_test"

# Hybrid hi-hat (kit recordings reshaped to the model: tracking, pass-through, WAV reading).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    hybrid_hat_test.cpp "$SRC/HybridHat.cpp" "$SRC/fftconvolver/AudioFFT.cpp" -o "$OUT/hybrid_hat_test"
"$OUT/hybrid_hat_test"

# Drum loops (sequence player, in step with the metronome).
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I"$SRC" \
    loop_player_test.cpp "$SRC/Metronome.cpp" -o "$OUT/loop_player_test" -lpthread
"$OUT/loop_player_test"
