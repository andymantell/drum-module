#pragma once

// A small FLAC encoder for exporting takes (no libFLAC dependency).
//
// Fixed block size (4096), fixed predictors of order 0..4 with Rice-coded
// residuals in up to 2^6 partitions, constant and verbatim subframes, and
// stereo decorrelation (independent, left/side, right/side or mid/side,
// whichever is smallest per frame). That is the same toolset as `flac -1`
// to `-2`; no LPC, so files are somewhat larger than `flac -8`.
// STREAMINFO is rewritten on finish() with the sample count; the MD5 field
// is left as zero, which the format defines as "not computed".
//
// Host-tested against ffmpeg's decoder (app/src/test/cpp/flac_test.cpp).

#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

class FlacEncoder {
public:
    static constexpr int kBlockSize = 4096;

    ~FlacEncoder();

    // bits: 16 or 24. channels: 1 or 2.
    bool open(const std::string& path, int sampleRate, int channels, int bits);
    // Interleaved integer samples, already in range for `bits`.
    bool write(const int32_t* interleaved, int frames);
    // Flushes the last (short) block and rewrites STREAMINFO. Returns false
    // if any write failed.
    bool finish();

private:
    void encodeFrame(int n);
    void writeSubframe(class BitWriter& bw, const int32_t* x, int n, int bps);

    FILE* f_ = nullptr;
    int rate_ = 48000, channels_ = 2, bits_ = 24;
    uint64_t totalFrames_ = 0;
    uint32_t frameNumber_ = 0;
    uint32_t minFrameBytes_ = 0xFFFFFF, maxFrameBytes_ = 0;
    bool ok_ = true;
    std::vector<int32_t> pending_; // interleaved, up to kBlockSize frames
    int pendingFrames_ = 0;
    std::vector<int32_t> ch_[4];   // left, right, mid, side
    std::vector<uint8_t> frame_;
};
