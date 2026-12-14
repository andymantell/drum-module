// JNI for SongNative.java: the song-file player (play-along from files).
// The Java side decodes the file (MediaExtractor + MediaCodec) and streams
// 16-bit stereo PCM in with beginLoad / append / finishLoad.

#include <jni.h>

#include <algorithm>
#include <memory>
#include <string>

#include "DrumEngine.h"

DrumEngine& jniEngine(); // jni_bridge.cpp

namespace {
// The track being decoded. Only the loader thread (one at a time, see
// SongPlayer.java) touches it.
std::unique_ptr<FilePlayer::Track> gPending;
int64_t gMaxFrames = 0;
// Longest song kept in memory: 15 minutes (~170 MB at 48 kHz).
constexpr int kMaxSeconds = 15 * 60;
} // namespace

#define JNI_FN(name) Java_dev_drummodule_proto_SongNative_##name

extern "C" {

JNIEXPORT void JNICALL JNI_FN(beginLoad)(JNIEnv*, jclass, jint rate, jlong expectedFrames)
{
    gPending = std::make_unique<FilePlayer::Track>();
    gPending->rate = std::clamp<int>(rate, 8000, 384000);
    gMaxFrames = int64_t(gPending->rate) * kMaxSeconds;
    if (expectedFrames > 0)
        gPending->pcm.reserve(size_t(std::min<int64_t>(expectedFrames + gPending->rate, gMaxFrames)) * 2);
}

// Returns false once the length limit is reached (the rest is dropped).
JNIEXPORT jboolean JNICALL JNI_FN(append)(JNIEnv* env, jclass, jshortArray stereo, jint frames)
{
    if (!gPending)
        return JNI_FALSE;
    const jsize len = env->GetArrayLength(stereo);
    frames = std::min<jint>(frames, len / 2);
    const int64_t room = gMaxFrames - gPending->frames();
    const int n = int(std::min<int64_t>(frames, std::max<int64_t>(0, room)));
    if (n > 0) {
        const size_t old = gPending->pcm.size();
        gPending->pcm.resize(old + size_t(n) * 2);
        env->GetShortArrayRegion(stereo, 0, n * 2, reinterpret_cast<jshort*>(gPending->pcm.data() + old));
    }
    return n == frames ? JNI_TRUE : JNI_FALSE;
}

// Swaps the decoded track in (stopped, at 0). Returns its length in seconds.
JNIEXPORT jdouble JNICALL JNI_FN(finishLoad)(JNIEnv*, jclass)
{
    if (!gPending || gPending->frames() == 0) {
        gPending.reset();
        return 0.0;
    }
    gPending->pcm.shrink_to_fit();
    jniEngine().filePlayer().setTrack(std::move(gPending));
    return jniEngine().filePlayer().durationSeconds();
}

JNIEXPORT void JNICALL JNI_FN(cancelLoad)(JNIEnv*, jclass) { gPending.reset(); }

JNIEXPORT void JNICALL JNI_FN(unload)(JNIEnv*, jclass) { jniEngine().filePlayer().setTrack(nullptr); }

JNIEXPORT void JNICALL JNI_FN(play)(JNIEnv*, jclass) { jniEngine().filePlayer().play(); }

JNIEXPORT void JNICALL JNI_FN(playAfterCountIn)(JNIEnv*, jclass) { jniEngine().filePlayer().playAfterCountIn(); }

JNIEXPORT void JNICALL JNI_FN(pause)(JNIEnv*, jclass) { jniEngine().filePlayer().pause(); }

JNIEXPORT void JNICALL JNI_FN(seek)(JNIEnv*, jclass, jdouble seconds) { jniEngine().filePlayer().seek(seconds); }

JNIEXPORT void JNICALL JNI_FN(setLoop)(JNIEnv*, jclass, jboolean on, jdouble a, jdouble b)
{
    jniEngine().filePlayer().setLoop(on, a, b);
}

JNIEXPORT void JNICALL JNI_FN(setSpeed)(JNIEnv*, jclass, jfloat speed) { jniEngine().filePlayer().setSpeed(speed); }

JNIEXPORT void JNICALL JNI_FN(setGain)(JNIEnv*, jclass, jfloat gain) { jniEngine().filePlayer().setGain(gain); }

// {transport (0 stopped, 1 waiting for count-in, 2 playing), position s,
//  duration s, speed, peak since last call, times played to the end}.
JNIEXPORT jdoubleArray JNICALL JNI_FN(state)(JNIEnv* env, jclass)
{
    const FilePlayer::State s = jniEngine().filePlayer().state();
    const jdouble v[6] = { double(s.transport), s.position, s.duration, double(s.speed), double(s.peak),
                           double(s.ended) };
    jdoubleArray a = env->NewDoubleArray(6);
    env->SetDoubleArrayRegion(a, 0, 6, v);
    return a;
}

JNIEXPORT jfloatArray JNICALL JNI_FN(waveform)(JNIEnv* env, jclass, jint buckets)
{
    const std::vector<float> w = jniEngine().filePlayer().waveform(buckets);
    jfloatArray a = env->NewFloatArray(jsize(w.size()));
    if (!w.empty())
        env->SetFloatArrayRegion(a, 0, jsize(w.size()), w.data());
    return a;
}

} // extern "C"
