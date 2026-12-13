#!/bin/sh
# Builds and runs the native host tests (USB audio driver, capture mixer)
# on the build machine (Linux).
set -e
cd "$(dirname "$0")"
SRC=../../main/cpp/usb
OUT="${TMPDIR:-/tmp}/usb_driver_test"
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC" \
    usb_driver_test.cpp "$SRC/UacDescriptors.cpp" "$SRC/UsbAudioDriver.cpp" -o "$OUT" -lpthread
"$OUT"

# Playback-capture mixer (header-only).
OUT2="${TMPDIR:-/tmp}/capture_mixer_test"
${CXX:-c++} -std=c++17 -Wall -Wextra -O1 -g -fsanitize=address,undefined -I../../main/cpp \
    capture_mixer_test.cpp -o "$OUT2"
"$OUT2"
