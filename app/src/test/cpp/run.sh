#!/bin/sh
# Builds and runs the USB audio driver tests on the build machine (Linux).
set -e
cd "$(dirname "$0")"
SRC=../../main/cpp/usb
OUT="${TMPDIR:-/tmp}/usb_driver_test"
${CXX:-c++} -std=c++17 -Wall -Wextra -g -fsanitize=address,undefined -I"$SRC" \
    usb_driver_test.cpp "$SRC/UacDescriptors.cpp" "$SRC/UsbAudioDriver.cpp" -o "$OUT" -lpthread
"$OUT"
