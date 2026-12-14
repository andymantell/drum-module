#pragma once

// Plays a song file (already decoded to 16-bit stereo PCM by the Java side)
// into the drum output, for playing along. Mixed after the drums like the
// playback capture, so the drum FX never touch it and it has its own level.
//
// Transport: play, pause, seek, an A-B loop, and a start that waits for the
// metronome's count-in to finish (sample-accurate: DrumEngine passes the
// frame where the count-in ended).
//
// Speed: 0.5x..1.25x without changing the pitch, by WSOLA (waveform-similarity
// overlap-add): the output is built from 40 ms Hann-windowed segments of the
// song, overlapped by half; each new segment is taken from near where the
// song should be at this speed, shifted by up to +-12 ms to where it best
// lines up with the previous segment's natural continuation. At 1.0x no
// search is done and the overlap-add rebuilds the song exactly. The same
// windows also give the 20 ms crossfades used for seeks, loop jumps and
// pauses. Converting from the file's sample rate to the output's (e.g. a
// 44.1 kHz MP3 into a 48 kHz stream) is done by reading the song at
// fractional positions (cubic interpolation).
//
// Threads: the UI thread calls the setters (atomics only); the loader thread
// calls setTrack; the audio thread calls render, which never blocks or
// allocates (it only try_locks the track). Self-contained, no Android
// headers, so the host tests can build it (app/src/test/cpp/file_player_test.cpp).

#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <vector>

class FilePlayer {
public:
    static constexpr float kMinSpeed = 0.5f;
    static constexpr float kMaxSpeed = 1.25f;
    static constexpr int kMaxOutputRate = 192000;

    struct Track {
        std::vector<int16_t> pcm; // interleaved stereo
        int rate = 48000;
        int64_t frames() const { return int64_t(pcm.size() / 2); }
    };

    FilePlayer();

    // --- Loading (not the audio thread). Replaces the track (nullptr
    //     unloads it); the old one is freed on the calling thread. Resets
    //     the transport: paused at 0, loop off. ---
    void setTrack(std::unique_ptr<Track> track);
    bool hasTrack();
    double durationSeconds();
    int trackRate();
    // Peak level (0..1) of each of `buckets` equal slices of the track.
    std::vector<float> waveform(int buckets);

    // --- Transport (UI thread; applied at the next buffer). ---
    void play();             // from the current position (from the start if at the end)
    void playAfterCountIn(); // waits, silent, until render gets a count-in end
    void pause();
    void seek(double seconds);
    // Loop between two points (seconds). Ignored while end - start < 0.2 s.
    void setLoop(bool on, double startSeconds, double endSeconds);
    void setSpeed(float speed);
    void setGain(float gain);

    enum Transport { Stopped = 0, Armed = 1, Playing = 2 };
    struct State {
        int transport;
        double position; // seconds into the song
        double duration;
        float speed;
        float peak;      // highest output sample since the last call
        int64_t ended;   // times the track has played to its end
    };
    State state();

    // --- Audio thread. Adds the song into the first two channels of out.
    //     countInEndOffset: frame in this buffer where the metronome's
    //     count-in ended, or -1. ---
    void render(float* out, int numFrames, int channels, int outRate, int countInEndOffset);

private:
    enum Cmd : uint32_t { CmdNone = 0, CmdPlay = 1, CmdArm = 2, CmdPause = 3 };
    enum Mode { Idle, Waiting, Running, FadingOut };

    void post(Cmd c);
    void setupRate(int outRate);
    void makeHop(const Track& t, double ratio);
    double search(const Track& t, double natural, double nominal);
    void readSegment(const Track& t, double start, double ratio);
    void beginFresh(int64_t frames);
    void publish(double ratio);

    // Track (audio thread try_locks).
    std::mutex trackMutex_;
    std::unique_ptr<Track> track_;
    std::atomic<uint32_t> trackGen_ { 0 };
    std::atomic<int64_t> trackFrames_ { 0 };
    std::atomic<int> trackRate_ { 48000 };

    // Settings / commands from the UI thread.
    std::atomic<uint32_t> cmd_ { 0 };      // seq << 2 | Cmd
    std::atomic<uint32_t> cmdSeq_ { 0 };
    std::atomic<int64_t> seekFrame_ { 0 };
    std::atomic<uint32_t> seekSeq_ { 0 };
    std::atomic<bool> loopOn_ { false };
    std::atomic<int64_t> loopA_ { 0 }, loopB_ { 0 };
    std::atomic<float> speed_ { 1.0f };
    std::atomic<float> gain_ { 1.0f };

    // Published by the audio thread.
    std::atomic<int> transportOut_ { Stopped };
    std::atomic<double> positionOut_ { 0.0 }; // source frames
    std::atomic<float> peakOut_ { 0.0f };
    std::atomic<int64_t> ended_ { 0 };

    // Audio thread only.
    uint32_t seenCmd_ = 0, seenSeek_ = 0;
    Mode mode_ = Idle;
    int outRate_ = 0;
    int hop_ = 0;              // output frames per hop (half a window)
    double anaPos_ = 0.0;      // where the next segment should start (source frames)
    double prevStart_ = 0.0;   // where the last segment did start
    bool havePrev_ = false;    // false: next segment crossfades in, no search
    bool freshStart_ = false;  // next segment starts from silence: short ramp, no window
    bool armPending_ = false;  // fading out, then wait for the count-in
    int outLeft_ = 0, outIdx_ = 0;
    float gainNow_ = 1.0f;
    std::vector<float> window_; // 2 * hop
    std::vector<float> seg_;    // stereo, 2 * hop frames
    std::vector<float> tail_;   // stereo, hop frames
    std::vector<float> outBuf_; // stereo, hop frames
    std::vector<float> ref_;    // mono reference for the search

    // Waveform overview, made by setTrack before the swap.
    std::mutex waveMutex_;
    std::vector<float> wave_;
    static constexpr int kWaveBuckets = 2000;
};
