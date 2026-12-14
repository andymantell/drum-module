#!/bin/sh
# Builds and runs the native host tests on the build machine (Linux):
# the USB audio driver and the metronome.
set -e
cd "$(dirname "$0")"
SRC=../../main/cpp
OUT="${TMPDIR:-/tmp}"
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC/usb" \
    usb_driver_test.cpp "$SRC/usb/UacDescriptors.cpp" "$SRC/usb/UsbAudioDriver.cpp" -o "$OUT/usb_driver_test" -lpthread
"$OUT/usb_driver_test"
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC" \
    metronome_test.cpp "$SRC/Metronome.cpp" -o "$OUT/metronome_test" -lpthread
"$OUT/metronome_test"
