#pragma once

// Minimal WAV writer and reader for recorded takes.
//
// Writer: interleaved PCM, 16 or 24 bit, any channel count. The header is
// rewritten by updateHeader() (the recorder calls it about once a second), so
// a take cut short by a crash still opens with nearly all of its audio.
// Reader: PCM 16/24/32 bit and 32-bit float, as float frames. If the data
// size in the header is missing or wrong (an unfinished file), it is worked
// out from the file size.
//
// Header-only and free of Android dependencies so the host tests build it.

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>
#include <vector>

class WavWriter {
public:
    ~WavWriter() { close(); }

    bool open(const std::string& path, int sampleRate, int channels, int bits)
    {
        close();
        f_ = std::fopen(path.c_str(), "wb");
        if (!f_)
            return false;
        rate_ = sampleRate;
        channels_ = channels;
        bits_ = bits;
        frames_ = 0;
        writeHeader();
        return true;
    }

    bool isOpen() const { return f_ != nullptr; }
    int64_t frames() const { return frames_; }

    // Interleaved float frames (channels_ values each), clipped to +-1.
    bool write(const float* data, int frames)
    {
        if (!f_ || frames <= 0)
            return f_ != nullptr;
        const int bytes = bits_ / 8;
        buf_.resize(size_t(frames) * size_t(channels_) * size_t(bytes));
        uint8_t* p = buf_.data();
        const int n = frames * channels_;
        if (bits_ == 16) {
            for (int i = 0; i < n; ++i) {
                const int32_t v = toInt(data[i], 32767.0f);
                p[0] = uint8_t(v);
                p[1] = uint8_t(v >> 8);
                p += 2;
            }
        } else {
            for (int i = 0; i < n; ++i) {
                const int32_t v = toInt(data[i], 8388607.0f);
                p[0] = uint8_t(v);
                p[1] = uint8_t(v >> 8);
                p[2] = uint8_t(v >> 16);
                p += 3;
            }
        }
        const bool ok = std::fwrite(buf_.data(), 1, buf_.size(), f_) == buf_.size();
        frames_ += frames;
        return ok;
    }

    // Rewrites the sizes in the header and flushes, leaving the file
    // position at the end.
    void updateHeader()
    {
        if (!f_)
            return;
        std::fflush(f_);
        const long end = std::ftell(f_);
        std::fseek(f_, 0, SEEK_SET);
        writeHeader();
        std::fseek(f_, end, SEEK_SET);
        std::fflush(f_);
    }

    void close()
    {
        if (!f_)
            return;
        updateHeader();
        std::fclose(f_);
        f_ = nullptr;
    }

    // Same rounding as write(), exposed for the FLAC export and tests.
    static int32_t toInt(float x, float scale)
    {
        if (!(x == x))
            x = 0.0f; // NaN
        const float v = std::max(-1.0f, std::min(1.0f, x)) * scale;
        return int32_t(std::lrint(v));
    }

private:
    static void put16(uint8_t* p, uint32_t v) { p[0] = uint8_t(v); p[1] = uint8_t(v >> 8); }
    static void put32(uint8_t* p, uint32_t v)
    {
        p[0] = uint8_t(v); p[1] = uint8_t(v >> 8); p[2] = uint8_t(v >> 16); p[3] = uint8_t(v >> 24);
    }

    void writeHeader()
    {
        uint8_t h[44];
        const uint32_t blockAlign = uint32_t(channels_ * bits_ / 8);
        const uint64_t data64 = uint64_t(frames_) * blockAlign;
        const uint32_t data = data64 > 0xFFFFFFF0ull ? 0xFFFFFFF0u : uint32_t(data64);
        std::memcpy(h, "RIFF", 4);
        put32(h + 4, 36 + data);
        std::memcpy(h + 8, "WAVEfmt ", 8);
        put32(h + 16, 16);
        put16(h + 20, 1); // PCM
        put16(h + 22, uint32_t(channels_));
        put32(h + 24, uint32_t(rate_));
        put32(h + 28, uint32_t(rate_) * blockAlign);
        put16(h + 32, blockAlign);
        put16(h + 34, uint32_t(bits_));
        std::memcpy(h + 36, "data", 4);
        put32(h + 40, data);
        std::fwrite(h, 1, sizeof(h), f_);
    }

    FILE* f_ = nullptr;
    int rate_ = 48000, channels_ = 2, bits_ = 24;
    int64_t frames_ = 0;
    std::vector<uint8_t> buf_;
};

class WavReader {
public:
    ~WavReader() { close(); }

    bool open(const std::string& path)
    {
        close();
        f_ = std::fopen(path.c_str(), "rb");
        if (!f_)
            return false;
        uint8_t h[12];
        if (std::fread(h, 1, 12, f_) != 12 || std::memcmp(h, "RIFF", 4) != 0 || std::memcmp(h + 8, "WAVE", 4) != 0)
            return fail();
        bool haveFmt = false;
        for (;;) {
            uint8_t ch[8];
            if (std::fread(ch, 1, 8, f_) != 8)
                return fail();
            const uint32_t size = get32(ch + 4);
            if (std::memcmp(ch, "fmt ", 4) == 0) {
                uint8_t fmt[40] = {};
                const uint32_t n = std::min<uint32_t>(size, sizeof(fmt));
                if (std::fread(fmt, 1, n, f_) != n)
                    return fail();
                if (size > n)
                    std::fseek(f_, long(size - n), SEEK_CUR);
                uint32_t tag = get16(fmt);
                if (tag == 0xFFFE && size >= 40)
                    tag = get16(fmt + 24); // WAVE_FORMAT_EXTENSIBLE sub-format
                channels_ = int(get16(fmt + 2));
                rate_ = int(get32(fmt + 4));
                bits_ = int(get16(fmt + 14));
                isFloat_ = tag == 3;
                if (!(tag == 1 || tag == 3) || channels_ < 1 || channels_ > 8 || rate_ <= 0
                    || !(bits_ == 16 || bits_ == 24 || bits_ == 32) || (isFloat_ && bits_ != 32))
                    return fail();
                haveFmt = true;
            } else if (std::memcmp(ch, "data", 4) == 0) {
                if (!haveFmt)
                    return fail();
                dataStart_ = std::ftell(f_);
                std::fseek(f_, 0, SEEK_END);
                const long fileEnd = std::ftell(f_);
                const int64_t avail = std::max<int64_t>(0, int64_t(fileEnd) - dataStart_);
                // Trust the header only when it fits in the file; an
                // unfinished take has a stale (smaller) or bogus size.
                int64_t bytes = size;
                if (size == 0 || int64_t(size) > avail || avail - int64_t(size) > frameBytes() * 2)
                    bytes = avail;
                frames_ = bytes / frameBytes();
                std::fseek(f_, dataStart_, SEEK_SET);
                pos_ = 0;
                return true;
            } else {
                std::fseek(f_, long(size + (size & 1)), SEEK_CUR);
            }
        }
    }

    void close()
    {
        if (f_)
            std::fclose(f_);
        f_ = nullptr;
    }

    int sampleRate() const { return rate_; }
    int channels() const { return channels_; }
    int64_t frames() const { return frames_; }
    int64_t position() const { return pos_; }

    bool seek(int64_t frame)
    {
        if (!f_)
            return false;
        frame = std::max<int64_t>(0, std::min(frame, frames_));
        pos_ = frame;
        return std::fseek(f_, long(dataStart_ + frame * frameBytes()), SEEK_SET) == 0;
    }

    // Reads up to `frames` frames as interleaved float (channels() values
    // each). Returns frames read (0 at the end).
    int read(float* out, int frames)
    {
        if (!f_)
            return 0;
        const int64_t left = frames_ - pos_;
        const int n = int(std::min<int64_t>(left, frames));
        if (n <= 0)
            return 0;
        const int fb = int(frameBytes());
        buf_.resize(size_t(n) * size_t(fb));
        const size_t got = std::fread(buf_.data(), 1, buf_.size(), f_);
        const int framesGot = int(got / size_t(fb));
        const int values = framesGot * channels_;
        const uint8_t* p = buf_.data();
        if (isFloat_) {
            for (int i = 0; i < values; ++i, p += 4) {
                float v;
                const uint32_t u = get32(p);
                std::memcpy(&v, &u, 4);
                out[i] = v;
            }
        } else if (bits_ == 16) {
            for (int i = 0; i < values; ++i, p += 2)
                out[i] = float(int16_t(get16(p))) / 32768.0f;
        } else if (bits_ == 24) {
            for (int i = 0; i < values; ++i, p += 3) {
                const int32_t v = int32_t(uint32_t(p[0]) << 8 | uint32_t(p[1]) << 16 | uint32_t(p[2]) << 24) >> 8;
                out[i] = float(v) / 8388608.0f;
            }
        } else {
            for (int i = 0; i < values; ++i, p += 4)
                out[i] = float(double(int32_t(get32(p))) / 2147483648.0);
        }
        pos_ += framesGot;
        return framesGot;
    }

private:
    bool fail()
    {
        close();
        return false;
    }
    int64_t frameBytes() const { return int64_t(channels_) * (bits_ / 8); }
    static uint32_t get16(const uint8_t* p) { return uint32_t(p[0]) | uint32_t(p[1]) << 8; }
    static uint32_t get32(const uint8_t* p)
    {
        return uint32_t(p[0]) | uint32_t(p[1]) << 8 | uint32_t(p[2]) << 16 | uint32_t(p[3]) << 24;
    }

    FILE* f_ = nullptr;
    int rate_ = 0, channels_ = 0, bits_ = 0;
    bool isFloat_ = false;
    long dataStart_ = 0;
    int64_t frames_ = 0, pos_ = 0;
    std::vector<uint8_t> buf_;
};
