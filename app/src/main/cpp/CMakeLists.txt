cmake_minimum_required(VERSION 3.22)
project(drumengine LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# ---------------------------------------------------------------------------
# sfizz (SFZ engine), pinned to a commit on its develop branch.
# Sources are downloaded once into <repo>/.deps and shared by all ABIs and
# build variants (build outputs stay in each variant's own .cxx folder).
# sfizz's own dependencies (abseil, simde, pugixml, ...) come in via CPM and
# are cached in the same place.
# ---------------------------------------------------------------------------
get_filename_component(DEPS_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../.deps" ABSOLUTE)
set(CPM_SOURCE_CACHE "${DEPS_DIR}/cpm" CACHE PATH "" FORCE)

set(SFIZZ_SHARED OFF CACHE BOOL "" FORCE)
set(SFIZZ_STATIC ON CACHE BOOL "" FORCE)
set(SFIZZ_RENDER OFF CACHE BOOL "" FORCE)
set(SFIZZ_JACK OFF CACHE BOOL "" FORCE)
set(SFIZZ_TESTS OFF CACHE BOOL "" FORCE)
set(SFIZZ_BENCHMARKS OFF CACHE BOOL "" FORCE)
set(SFIZZ_DEMOS OFF CACHE BOOL "" FORCE)
set(SFIZZ_DEVTOOLS OFF CACHE BOOL "" FORCE)

include(FetchContent)
FetchContent_Declare(sfizz
    GIT_REPOSITORY https://github.com/sfztools/sfizz.git
    # develop, 2026-12-12. sfizz 1.2.3 (latest tag) predates its Android support.
    GIT_TAG f9336e5570d0e7c090904ebcceea1add9a49126b
    SOURCE_DIR "${DEPS_DIR}/sfizz-f9336e5"
)
FetchContent_MakeAvailable(sfizz)

# Oboe comes from the com.google.oboe:oboe AAR via prefab.
find_package(oboe REQUIRED CONFIG)

add_library(drumengine SHARED
    CymbalChoke.cpp
    HatBlend.cpp
    SynthHat.cpp
    HybridHat.cpp
    DrumEngine.cpp
    ConvReverb.cpp
    DrumFx.cpp
    cloudseed/Parameters.cpp
    cloudseed/DSP/Biquad.cpp
    cloudseed/DSP/RandomBuffer.cpp
    fftconvolver/AudioFFT.cpp
    fftconvolver/FFTConvolver.cpp
    fftconvolver/TwoStageFFTConvolver.cpp
    fftconvolver/Utilities.cpp
    KitMixer.cpp
    KitVelocityLayers.cpp
    Metronome.cpp
    FilePlayer.cpp
    jni_file_player.cpp
    MidiParser.cpp
    SfzGroupRouting.cpp
    jni_bridge.cpp
    take/FlacEncoder.cpp
    take/TakeFiles.cpp
    take/TakePlayer.cpp
    take/TakeRecorder.cpp
    take/TakeRender.cpp
    usb/UacDescriptors.cpp
    usb/UsbAudioDriver.cpp
    usb/UsbIo.cpp
)

target_compile_options(drumengine PRIVATE -Wall -Wextra -O2)

# SfzGroupRouting.cpp reads sfizz's internal region list (see its header),
# so the target needs sfizz's internal include paths and the same defines the
# library was compiled with (sfizz::compile_options).
target_link_libraries(drumengine
    sfizz::internal
    sfizz::compile_options
    sfizz::static
    oboe::oboe
    amidi
    android
    log
)
