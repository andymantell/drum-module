#include <jni.h>

#include <amidi/AMidi.h>

#include <atomic>
#include <atomic>
#include <ctime>
#include <algorithm>
#include <memory>
#include <string>
#include <vector>

#include "DrumEngine.h"
#include "take/TakeFiles.h"
#include "take/TakeRender.h"

namespace {
std::unique_ptr<DrumEngine> gEngine;

DrumEngine& engine()
{
    if (!gEngine)
        gEngine = std::make_unique<DrumEngine>();
    return *gEngine;
}

// Offline take jobs (export, re-render): one at a time, from a Java worker thread.
std::atomic<float> gJobProgress { 0.0f };
std::atomic<bool> gJobCancel { false };

jstring errOrNull(JNIEnv* env, const std::string& err)
{
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

std::string toString(JNIEnv* env, jstring s)
{
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out(c);
    env->ReleaseStringUTFChars(s, c);
    return out;
}
} // namespace

// For the other JNI files (jni_file_player.cpp).
DrumEngine& jniEngine() { return engine(); }

#define JNI_FN(name) Java_dev_drummodule_proto_NativeEngine_##name

extern "C" {

JNIEXPORT jboolean JNICALL JNI_FN(startAudio)(JNIEnv*, jclass, jint deviceId, jint bursts)
{
    return engine().startAudio(deviceId, bursts);
}

// Returns the setup report; usbActive() says whether it worked.
JNIEXPORT jstring JNICALL JNI_FN(startUsbAudio)(JNIEnv* env, jclass, jint fd, jbyteArray descriptors,
                                               jint rate, jint urbMicros, jint urbCount,
                                               jint minChannels, jboolean directMidi,
                                               jboolean probeOnly)
{
    std::vector<uint8_t> desc;
    if (descriptors) {
        const jsize n = env->GetArrayLength(descriptors);
        desc.resize(size_t(n));
        env->GetByteArrayRegion(descriptors, 0, n, reinterpret_cast<jbyte*>(desc.data()));
    }
    UsbAudioOptions opt;
    opt.preferredRate = rate;
    opt.urbMicros = urbMicros;
    opt.urbCount = urbCount;
    opt.minChannels = minChannels;
    opt.directMidi = directMidi;
    opt.probeOnly = probeOnly;
    engine().startUsbAudio(fd, std::move(desc), opt);
    return env->NewStringUTF(engine().usbReport().c_str());
}

JNIEXPORT void JNICALL JNI_FN(stopUsbAudio)(JNIEnv*, jclass)
{
    engine().stopUsbAudio();
}

JNIEXPORT jboolean JNICALL JNI_FN(usbActive)(JNIEnv*, jclass)
{
    return engine().usbActive();
}

JNIEXPORT jboolean JNICALL JNI_FN(usbGone)(JNIEnv*, jclass)
{
    return engine().usbGone();
}

JNIEXPORT jboolean JNICALL JNI_FN(usbMidiActive)(JNIEnv*, jclass)
{
    return engine().usbMidiActive();
}

JNIEXPORT jstring JNICALL JNI_FN(usbReport)(JNIEnv* env, jclass)
{
    return env->NewStringUTF(engine().usbReport().c_str());
}

JNIEXPORT void JNICALL JNI_FN(stopAudio)(JNIEnv*, jclass)
{
    engine().stopAudio();
}

JNIEXPORT jint JNICALL JNI_FN(currentDeviceId)(JNIEnv*, jclass)
{
    return engine().currentDeviceId();
}

JNIEXPORT void JNICALL JNI_FN(setBufferBursts)(JNIEnv*, jclass, jint bursts)
{
    engine().setBufferBursts(bursts);
}

JNIEXPORT jstring JNICALL JNI_FN(loadSfz)(JNIEnv* env, jclass, jstring path)
{
    std::string err = engine().loadSfz(toString(env, path));
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

// Returns boolean[128]: true where the loaded kit has a note-on region for that note.
JNIEXPORT jbooleanArray JNICALL JNI_FN(kitKeys)(JNIEnv* env, jclass)
{
    bool keys[128];
    engine().kitKeys(keys);
    jboolean vals[128];
    for (int k = 0; k < 128; ++k)
        vals[k] = keys[k] ? JNI_TRUE : JNI_FALSE;
    jbooleanArray arr = env->NewBooleanArray(128);
    env->SetBooleanArrayRegion(arr, 0, 128, vals);
    return arr;
}

// Returns String[128]: the sample file of the loudest region on each note, null where none.
JNIEXPORT jobjectArray JNICALL JNI_FN(kitKeySamples)(JNIEnv* env, jclass)
{
    std::string files[128];
    engine().kitKeySamples(files);
    jobjectArray arr = env->NewObjectArray(128, env->FindClass("java/lang/String"), nullptr);
    for (int k = 0; k < 128; ++k) {
        if (files[k].empty())
            continue;
        jstring s = env->NewStringUTF(files[k].c_str());
        env->SetObjectArrayElement(arr, k, s);
        env->DeleteLocalRef(s);
    }
    return arr;
}

JNIEXPORT jboolean JNICALL JNI_FN(openMidi)(JNIEnv* env, jclass, jobject midiDevice, jint port)
{
    AMidiDevice* device = nullptr;
    if (AMidiDevice_fromJava(env, midiDevice, &device) != AMEDIA_OK || !device)
        return JNI_FALSE;
    return engine().openMidi(device, port);
}

JNIEXPORT void JNICALL JNI_FN(closeMidi)(JNIEnv*, jclass)
{
    engine().closeMidi();
}

JNIEXPORT void JNICALL JNI_FN(testHit)(JNIEnv*, jclass, jint note, jint velocity)
{
    engine().testHit(note, velocity);
}

JNIEXPORT void JNICALL JNI_FN(setNoteMap)(JNIEnv*, jclass, jint padNote, jint kitNote)
{
    engine().setNoteMap(padNote, kitNote);
}

JNIEXPORT void JNICALL JNI_FN(setClickMode)(JNIEnv*, jclass, jboolean on)
{
    engine().setClickMode(on);
}

JNIEXPORT void JNICALL JNI_FN(setChokeGroup)(JNIEnv*, jclass, jint padNote, jint group)
{
    engine().setChokeGroup(padNote, group);
}

JNIEXPORT void JNICALL JNI_FN(resetNoteMap)(JNIEnv*, jclass)
{
    engine().resetNoteMap();
}

JNIEXPORT void JNICALL JNI_FN(setHiHatSplit)(JNIEnv*, jclass, jint padNote, jint openNote, jint closedNote)
{
    engine().setHiHatSplit(padNote, openNote, closedNote);
}

JNIEXPORT void JNICALL JNI_FN(setHiHatHalfNote)(JNIEnv*, jclass, jint halfNote)
{
    engine().setHiHatHalfNote(halfNote);
}

JNIEXPORT void JNICALL JNI_FN(setHiHatXfade)(JNIEnv*, jclass, jboolean on)
{
    engine().setHiHatXfade(on);
}

// Synthesised hi-hat: the model file's bytes, or null to turn it off.
// Returns null when done, else an error message. Not on the UI thread (~0.1 s).
JNIEXPORT jstring JNICALL JNI_FN(setSynthHat)(JNIEnv* env, jclass, jbyteArray model)
{
    std::vector<uint8_t> data;
    if (model) {
        const jsize n = env->GetArrayLength(model);
        data.resize(size_t(n));
        env->GetByteArrayRegion(model, 0, n, reinterpret_cast<jbyte*>(data.data()));
    }
    const std::string err = engine().setSynthHat(data.empty() ? nullptr : data.data(), data.size());
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

// Hybrid hi-hat: the model file's bytes and the kit's folder (its recordings are
// read from there), or null to turn it off. Returns null when done, else an
// error message. Not on the UI thread (reads ~40 MB of samples).
JNIEXPORT jstring JNICALL JNI_FN(setHybridHat)(JNIEnv* env, jclass, jbyteArray model, jstring kitDir)
{
    std::vector<uint8_t> data;
    std::string dir;
    if (model && kitDir) {
        const jsize n = env->GetArrayLength(model);
        data.resize(size_t(n));
        env->GetByteArrayRegion(model, 0, n, reinterpret_cast<jbyte*>(data.data()));
        const char* c = env->GetStringUTFChars(kitDir, nullptr);
        dir = c ? c : "";
        if (c)
            env->ReleaseStringUTFChars(kitDir, c);
    }
    const std::string err = engine().setHybridHat(data.empty() ? nullptr : data.data(), data.size(), dir);
    return err.empty() ? nullptr : env->NewStringUTF(err.c_str());
}

JNIEXPORT void JNICALL JNI_FN(setHiHatAltCc)(JNIEnv*, jclass, jint cc, jboolean highIsOpen)
{
    engine().setHiHatAltCc(cc, highIsOpen);
}

JNIEXPORT void JNICALL JNI_FN(setCcMap)(JNIEnv*, jclass, jint fromCc, jint toCc, jboolean invert)
{
    engine().setCcMap(fromCc, toCc, invert);
}

JNIEXPORT void JNICALL JNI_FN(resetCcMap)(JNIEnv*, jclass)
{
    engine().resetCcMap();
}

JNIEXPORT void JNICALL JNI_FN(setHiHatPedal)(JNIEnv* env, jclass, jint pedalCc, jbyteArray lut, jint closedFrom)
{
    if (lut && env->GetArrayLength(lut) >= 128) {
        uint8_t buf[128];
        env->GetByteArrayRegion(lut, 0, 128, reinterpret_cast<jbyte*>(buf));
        engine().setHiHatPedal(pedalCc, buf, closedFrom);
    } else {
        engine().setHiHatPedal(-1, nullptr, closedFrom);
    }
}

JNIEXPORT void JNICALL JNI_FN(setFootSplash)(JNIEnv*, jclass, jint kitNote, jint windowMs)
{
    engine().setFootSplash(kitNote, windowMs);
}

JNIEXPORT jintArray JNICALL JNI_FN(hiHatState)(JNIEnv* env, jclass)
{
    int v[4];
    engine().hiHatState(v);
    jint vals[4] = { v[0], v[1], v[2], v[3] };
    jintArray arr = env->NewIntArray(4);
    env->SetIntArrayRegion(arr, 0, 4, vals);
    return arr;
}

JNIEXPORT jintArray JNICALL JNI_FN(kitPedalZones)(JNIEnv* env, jclass, jint kitNote)
{
    const std::vector<uint16_t> zones = engine().kitPedalZones(kitNote);
    std::vector<jint> vals(zones.begin(), zones.end());
    jintArray arr = env->NewIntArray(jsize(vals.size()));
    if (!vals.empty())
        env->SetIntArrayRegion(arr, 0, jsize(vals.size()), vals.data());
    return arr;
}

JNIEXPORT jstring JNICALL JNI_FN(hiHatLadder)(JNIEnv* env, jclass, jint openKey, jint halfKey, jint closedKey)
{
    return env->NewStringUTF(engine().hiHatLadder(openKey, halfKey, closedKey).c_str());
}

JNIEXPORT jint JNICALL JNI_FN(ccValue)(JNIEnv*, jclass, jint cc)
{
    return engine().ccValue(cc);
}

// Returns {hit count, last pad note (-1 if none), last velocity}.
JNIEXPORT jlongArray JNICALL JNI_FN(lastHit)(JNIEnv* env, jclass)
{
    int64_t count = 0;
    int note = -1, vel = 0;
    engine().lastHit(count, note, vel);
    jlong vals[3] = { count, note, vel };
    jlongArray arr = env->NewLongArray(3);
    env->SetLongArrayRegion(arr, 0, 3, vals);
    return arr;
}

// maps: 128 * 128 bytes, [pad note * 128 + raw velocity] -> played velocity.
JNIEXPORT void JNICALL JNI_FN(setVelocityMaps)(JNIEnv* env, jclass, jbyteArray maps)
{
    if (!maps || env->GetArrayLength(maps) < 128 * 128)
        return;
    std::vector<uint8_t> buf(128 * 128);
    env->GetByteArrayRegion(maps, 0, 128 * 128, reinterpret_cast<jbyte*>(buf.data()));
    engine().setVelocityMaps(buf.data());
}

// Returns {total hit count, packed hits since `since`...}; see DrumEngine::hitsSince.
JNIEXPORT jlongArray JNICALL JNI_FN(hitsSince)(JNIEnv* env, jclass, jlong since)
{
    std::vector<uint32_t> hits;
    const int64_t count = engine().hitsSince(since, hits);
    std::vector<jlong> vals;
    vals.reserve(hits.size() + 1);
    vals.push_back(count);
    for (uint32_t h : hits)
        vals.push_back(jlong(h));
    jlongArray arr = env->NewLongArray(jsize(vals.size()));
    env->SetLongArrayRegion(arr, 0, jsize(vals.size()), vals.data());
    return arr;
}

JNIEXPORT jintArray JNICALL JNI_FN(kitVelocityLayers)(JNIEnv* env, jclass, jint kitNote)
{
    const std::vector<uint8_t> layers = engine().kitVelocityLayers(kitNote);
    std::vector<jint> vals(layers.begin(), layers.end());
    jintArray arr = env->NewIntArray(jsize(vals.size()));
    if (!vals.empty())
        env->SetIntArrayRegion(arr, 0, jsize(vals.size()), vals.data());
    return arr;
}

// Returns {CC message count, last CC number (-1 if none), last CC value}.
JNIEXPORT jlongArray JNICALL JNI_FN(lastCc)(JNIEnv* env, jclass)
{
    int64_t count = 0;
    int cc = -1, value = 0;
    engine().lastCc(count, cc, value);
    jlong vals[3] = { count, cc, value };
    jlongArray arr = env->NewLongArray(3);
    env->SetLongArrayRegion(arr, 0, 3, vals);
    return arr;
}

JNIEXPORT void JNICALL JNI_FN(resetStats)(JNIEnv*, jclass)
{
    engine().resetStats();
}

JNIEXPORT jstring JNICALL JNI_FN(stats)(JNIEnv* env, jclass)
{
    return env->NewStringUTF(engine().statsText().c_str());
}

// ---------------------------------------------------------------------------
// Metronome
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL JNI_FN(metronomeSetBpm)(JNIEnv*, jclass, jfloat bpm)
{
    engine().metronome().setBpm(bpm);
}

JNIEXPORT void JNICALL JNI_FN(metronomeSetTimeSignature)(JNIEnv*, jclass, jint beatsPerBar, jint accentMask)
{
    engine().metronome().setTimeSignature(beatsPerBar, uint32_t(accentMask));
}

JNIEXPORT void JNICALL JNI_FN(metronomeSetSound)(JNIEnv*, jclass, jint sound)
{
    engine().metronome().setSound(sound);
}

JNIEXPORT void JNICALL JNI_FN(metronomeSetLevel)(JNIEnv*, jclass, jfloat level)
{
    engine().metronome().setLevel(level);
}

JNIEXPORT void JNICALL JNI_FN(metronomeStart)(JNIEnv*, jclass)
{
    engine().metronome().start();
}

JNIEXPORT void JNICALL JNI_FN(metronomeStop)(JNIEnv*, jclass)
{
    engine().metronome().stop();
}

JNIEXPORT void JNICALL JNI_FN(metronomeCountIn)(JNIEnv*, jclass, jint bars, jboolean keepRunning)
{
    engine().metronome().countIn(bars, keepRunning);
}

JNIEXPORT jfloat JNICALL JNI_FN(metronomeTap)(JNIEnv*, jclass)
{
    timespec ts {};
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return engine().metronome().tap(int64_t(ts.tv_sec) * 1000000000LL + ts.tv_nsec);
}

// Returns {running 0/1, beat in bar (-1 = none), total clicks, count-in clicks
// left, count-ins finished, bpm x 100}.
JNIEXPORT jlongArray JNICALL JNI_FN(metronomeState)(JNIEnv* env, jclass)
{
    const Metronome::State st = engine().metronome().state();
    jlong vals[6] = { st.running ? 1 : 0, st.beat, st.beats, st.countInLeft, st.countInsDone,
                      jlong(st.bpm * 100.0f + 0.5f) };
    jlongArray arr = env->NewLongArray(6);
    env->SetLongArrayRegion(arr, 0, 6, vals);
    return arr;
}

// ---------------------------------------------------------------------------
// Drum loops (Loops tab)
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL JNI_FN(loopSetSequence)(JNIEnv* env, jclass, jfloatArray beats, jbyteArray notes,
                                               jbyteArray velocities, jfloat lengthBeats, jint beatsPerBar,
                                               jboolean repeat, jint id, jint switchMode)
{
    const jsize n = env->GetArrayLength(beats);
    if (env->GetArrayLength(notes) != n || env->GetArrayLength(velocities) != n)
        return;
    auto seq = std::make_unique<LoopPlayer::Sequence>();
    std::vector<jfloat> b(static_cast<size_t>(n));
    std::vector<jbyte> nt(static_cast<size_t>(n)), v(static_cast<size_t>(n));
    if (n > 0) {
        env->GetFloatArrayRegion(beats, 0, n, b.data());
        env->GetByteArrayRegion(notes, 0, n, nt.data());
        env->GetByteArrayRegion(velocities, 0, n, v.data());
    }
    seq->events.reserve(size_t(n));
    for (jsize i = 0; i < n; ++i)
        seq->events.push_back({ double(b[size_t(i)]), uint8_t(nt[size_t(i)] & 0x7F), uint8_t(v[size_t(i)] & 0x7F) });
    seq->lengthBeats = lengthBeats;
    seq->beatsPerBar = beatsPerBar;
    seq->repeat = repeat;
    seq->id = id;
    engine().loops().setSequence(std::move(seq), LoopPlayer::Switch(std::clamp(int(switchMode), 0, 2)));
}

JNIEXPORT void JNICALL JNI_FN(loopStart)(JNIEnv*, jclass)
{
    engine().loops().start();
}

JNIEXPORT void JNICALL JNI_FN(loopStop)(JNIEnv*, jclass)
{
    engine().loops().stop();
}

JNIEXPORT void JNICALL JNI_FN(loopSetNoteMap)(JNIEnv* env, jclass, jbyteArray map)
{
    if (env->GetArrayLength(map) < 128)
        return;
    jbyte raw[128];
    env->GetByteArrayRegion(map, 0, 128, raw);
    uint8_t m[128];
    for (int i = 0; i < 128; ++i)
        m[i] = uint8_t(raw[i]);
    engine().loops().setNoteMap(m);
}

JNIEXPORT void JNICALL JNI_FN(loopSetDynamics)(JNIEnv*, jclass, jfloat scale)
{
    engine().loops().setDynamics(scale);
}

JNIEXPORT void JNICALL JNI_FN(loopSetClickAlong)(JNIEnv*, jclass, jboolean on)
{
    engine().loops().setClickAlong(on);
}

// {running 0/1, position in beats, playing sequence id (-1 none), times a
// one-shot sequence has finished}.
JNIEXPORT jdoubleArray JNICALL JNI_FN(loopState)(JNIEnv* env, jclass)
{
    const LoopPlayer::State st = engine().loops().state();
    jdouble vals[4] = { st.running ? 1.0 : 0.0, st.beat, double(st.seqId), double(st.endedCount) };
    jdoubleArray arr = env->NewDoubleArray(4);
    env->SetDoubleArrayRegion(arr, 0, 4, vals);
    return arr;
}

// {total loop notes played, then the app notes played since `since`}.
JNIEXPORT jlongArray JNICALL JNI_FN(loopHitsSince)(JNIEnv* env, jclass, jlong since)
{
    std::vector<uint8_t> notes;
    const int64_t total = engine().loops().hitsSince(since, notes);
    std::vector<jlong> vals;
    vals.reserve(notes.size() + 1);
    vals.push_back(total);
    for (uint8_t n : notes)
        vals.push_back(n);
    jlongArray arr = env->NewLongArray(jsize(vals.size()));
    env->SetLongArrayRegion(arr, 0, jsize(vals.size()), vals.data());
    return arr;
}

// ---- Playback capture (other apps' audio mixed into the output) ----

JNIEXPORT void JNICALL JNI_FN(setCaptureActive)(JNIEnv*, jclass, jboolean on, jint sampleRate)
{
    CaptureMixer& c = engine().capture();
    if (on)
        c.setInputRate(sampleRate);
    c.setActive(on);
}

JNIEXPORT void JNICALL JNI_FN(pushCapture)(JNIEnv* env, jclass, jfloatArray stereo, jint frames)
{
    const jsize len = env->GetArrayLength(stereo);
    frames = std::min<jint>(frames, len / 2);
    if (frames <= 0)
        return;
    void* data = env->GetPrimitiveArrayCritical(stereo, nullptr);
    if (!data)
        return;
    engine().capture().push(static_cast<const float*>(data), frames);
    env->ReleasePrimitiveArrayCritical(stereo, data, JNI_ABORT);
}

JNIEXPORT void JNICALL JNI_FN(setCaptureGain)(JNIEnv*, jclass, jfloat gain)
{
    engine().capture().setGain(gain);
}

JNIEXPORT void JNICALL JNI_FN(setCaptureTargetMs)(JNIEnv*, jclass, jint ms)
{
    engine().capture().setTargetMs(ms);
}

// {active, input rate, buffer ms, target ms, rate trim ppm, input peak, mixed
//  peak, underruns, skips, dropped frames}. Peaks are since the last call, so
// only one caller (the play-along panel) should poll this.
JNIEXPORT jdoubleArray JNICALL JNI_FN(captureInfo)(JNIEnv* env, jclass)
{
    CaptureMixer& c = engine().capture();
    const CaptureMixer::Stats st = c.takeStats();
    const double rate = std::max(1, c.inputRate());
    const jdouble v[10] = { c.active() ? 1.0 : 0.0, double(c.inputRate()), st.fillFrames * 1000.0 / rate,
                            double(c.targetMs()), double(st.ratioPpm), double(st.inPeak), double(st.outPeak),
                            double(st.underruns), double(st.skips), double(st.overflowFrames) };
    jdoubleArray a = env->NewDoubleArray(10);
    env->SetDoubleArrayRegion(a, 0, 10, v);
    return a;
}

JNIEXPORT jstring JNICALL JNI_FN(captureStats)(JNIEnv* env, jclass)
{
    return env->NewStringUTF(engine().captureStatsText().c_str());
}

// ---------------------------------------------------------------------------
// Drum-bus FX and master volume
// ---------------------------------------------------------------------------

JNIEXPORT void JNICALL JNI_FN(fxSetCompressor)(JNIEnv*, jclass, jboolean on, jfloat thresholdDb, jfloat ratio,
                                               jfloat attackMs, jfloat releaseMs, jfloat makeupDb)
{
    engine().fx().setCompressor(on, thresholdDb, ratio, attackMs, releaseMs, makeupDb);
}

JNIEXPORT void JNICALL JNI_FN(fxSetReverb)(JNIEnv*, jclass, jboolean on, jint type, jfloat size, jfloat decaySeconds,
                                           jfloat mix)
{
    engine().fx().setReverb(on, type, size, decaySeconds, mix);
}

JNIEXPORT void JNICALL JNI_FN(fxSetSend)(JNIEnv*, jclass, jint group, jfloat level)
{
    engine().fx().setSend(group, level);
}

JNIEXPORT void JNICALL JNI_FN(fxSetReverbImpulse)(JNIEnv*, jclass, jboolean on)
{
    engine().fx().setReverbImpulse(on);
}

JNIEXPORT void JNICALL JNI_FN(fxSetImpulseFile)(JNIEnv* env, jclass, jstring path)
{
    engine().fx().setImpulseFile(toString(env, path));
}

JNIEXPORT jstring JNICALL JNI_FN(fxImpulseStatus)(JNIEnv* env, jclass)
{
    return env->NewStringUTF(engine().fx().impulseStatus().c_str());
}

JNIEXPORT jfloat JNICALL JNI_FN(fxTakeGainReduction)(JNIEnv*, jclass)
{
    return engine().fx().takeGainReductionDb();
}

JNIEXPORT void JNICALL JNI_FN(setMasterVolume)(JNIEnv*, jclass, jfloat gain)
{
    engine().setMasterVolume(gain);
}

// ---- Kit mixer and output routing ----

JNIEXPORT void JNICALL JNI_FN(mixSetChannel)(JNIEnv*, jclass, jint channel, jfloat gain, jfloat pan,
                                             jboolean mute, jboolean solo)
{
    engine().mixer().setChannel(channel, gain, pan, mute, solo);
}

JNIEXPORT void JNICALL JNI_FN(mixSetComp)(JNIEnv*, jclass, jint channel, jboolean on, jfloat thresholdDb,
                                          jfloat ratio, jfloat attackMs, jfloat releaseMs, jfloat makeupDb)
{
    engine().mixer().setChannelComp(channel, on, thresholdDb, ratio, attackMs, releaseMs, makeupDb);
}

JNIEXPORT jfloat JNICALL JNI_FN(mixTakeCompReduction)(JNIEnv*, jclass, jint channel)
{
    return engine().mixer().takeChannelGainReduction(channel);
}

JNIEXPORT void JNICALL JNI_FN(fxSetCompressorExtras)(JNIEnv*, jclass, jfloat mix, jfloat sidechainHz)
{
    engine().fx().setCompressorExtras(mix, sidechainHz);
}

JNIEXPORT void JNICALL JNI_FN(fxSetLimiter)(JNIEnv*, jclass, jboolean on, jfloat ceilingDb)
{
    engine().fx().setLimiter(on, ceilingDb);
}

JNIEXPORT jfloat JNICALL JNI_FN(fxTakeLimiterReduction)(JNIEnv*, jclass)
{
    return engine().fx().takeLimiterReductionDb();
}

JNIEXPORT jfloat JNICALL JNI_FN(fxBusPeakDb)(JNIEnv*, jclass)
{
    return engine().fx().busPeakDb();
}

JNIEXPORT void JNICALL JNI_FN(mixSetTune)(JNIEnv*, jclass, jint channel, jfloat cents)
{
    engine().setChannelTune(channel, cents);
}

JNIEXPORT void JNICALL JNI_FN(mixSetRoute)(JNIEnv*, jclass, jint channel, jint dest, jboolean alsoMain)
{
    engine().mixer().setRoute(channel, dest, alsoMain);
}

JNIEXPORT void JNICALL JNI_FN(mixSetSourceRoute)(JNIEnv*, jclass, jint source, jint dest, jboolean alsoMain)
{
    engine().mixer().setSourceRoute(source, dest, alsoMain);
}

JNIEXPORT void JNICALL JNI_FN(mixSetMainOutput)(JNIEnv*, jclass, jint firstChannel)
{
    engine().mixer().setMainOutput(firstChannel);
}

JNIEXPORT jint JNICALL JNI_FN(mixChannelsNeeded)(JNIEnv*, jclass)
{
    return engine().mixer().channelsNeeded();
}

JNIEXPORT void JNICALL JNI_FN(mixTakePeaks)(JNIEnv* env, jclass, jfloatArray out)
{
    if (!out)
        return;
    const jsize n = std::min<jsize>(env->GetArrayLength(out), KitMixer::kNumChannels);
    float v[KitMixer::kNumChannels];
    for (int c = 0; c < n; ++c)
        v[c] = engine().mixer().takePeak(c);
    env->SetFloatArrayRegion(out, 0, n, v);
}

JNIEXPORT void JNICALL JNI_FN(setKitNoteChannels)(JNIEnv* env, jclass, jbyteArray channels)
{
    if (!channels || env->GetArrayLength(channels) < 128)
        return;
    uint8_t t[128];
    env->GetByteArrayRegion(channels, 0, 128, reinterpret_cast<jbyte*>(t));
    engine().setKitNoteChannels(t);
}

JNIEXPORT jstring JNICALL JNI_FN(mixerState)(JNIEnv* env, jclass)
{
    std::string why;
    const int s = engine().mixerState(why);
    const std::string text = std::to_string(s) + ":" + why;
    return env->NewStringUTF(text.c_str());
}

JNIEXPORT jint JNICALL JNI_FN(outputChannels)(JNIEnv*, jclass)
{
    return engine().outputChannels();
}

// ---- Recording takes ----

JNIEXPORT jstring JNICALL JNI_FN(recStart)(JNIEnv* env, jclass, jstring dir, jint maxSeconds)
{
    std::string err;
    engine().recorder().start(toString(env, dir), maxSeconds, err);
    return errOrNull(env, err);
}

JNIEXPORT void JNICALL JNI_FN(recStop)(JNIEnv*, jclass)
{
    engine().recorder().stop();
}

// {recording, sample rate, frames, dropped frames, peak drums, peak click, peak track, events}
JNIEXPORT jdoubleArray JNICALL JNI_FN(recStatus)(JNIEnv* env, jclass)
{
    const TakeRecorder::Status s = engine().recorder().status();
    const jdouble v[8] = { s.recording ? 1.0 : 0.0, double(s.sampleRate), double(s.frames), double(s.dropped),
                           s.peak[0], s.peak[1], s.peak[2], double(s.events) };
    jdoubleArray out = env->NewDoubleArray(8);
    env->SetDoubleArrayRegion(out, 0, 8, v);
    return out;
}

// Why the last take ended by itself, then any error; "" if neither.
JNIEXPORT jstring JNICALL JNI_FN(recMessage)(JNIEnv* env, jclass)
{
    const TakeRecorder::Status s = engine().recorder().status();
    std::string m;
    if (!s.endReason.empty())
        m = "Recording stopped because " + s.endReason + ".";
    if (!s.error.empty())
        m += (m.empty() ? "" : " ") + s.error;
    return env->NewStringUTF(m.c_str());
}

JNIEXPORT jstring JNICALL JNI_FN(takeOpen)(JNIEnv* env, jclass, jobjectArray stems)
{
    std::vector<std::string> paths;
    const jsize n = env->GetArrayLength(stems);
    for (jsize i = 0; i < n; ++i) {
        jstring s = static_cast<jstring>(env->GetObjectArrayElement(stems, i));
        paths.push_back(s ? toString(env, s) : std::string());
        if (s)
            env->DeleteLocalRef(s);
    }
    std::string err;
    engine().takePlayer().open(paths, err);
    return errOrNull(env, err);
}

JNIEXPORT void JNICALL JNI_FN(takeClose)(JNIEnv*, jclass)
{
    engine().takePlayer().close();
}

JNIEXPORT void JNICALL JNI_FN(takePlay)(JNIEnv*, jclass)
{
    engine().takePlayer().play();
}

JNIEXPORT void JNICALL JNI_FN(takePause)(JNIEnv*, jclass)
{
    engine().takePlayer().pause();
}

JNIEXPORT void JNICALL JNI_FN(takeSeek)(JNIEnv*, jclass, jlong frame)
{
    engine().takePlayer().seek(frame);
}

JNIEXPORT void JNICALL JNI_FN(takeSetGain)(JNIEnv*, jclass, jint stem, jfloat gain)
{
    engine().takePlayer().setGain(stem, gain);
}

// {loaded, playing, sample rate, position, length}
JNIEXPORT jlongArray JNICALL JNI_FN(takeStatus)(JNIEnv* env, jclass)
{
    const TakePlayer::Status s = engine().takePlayer().status();
    const jlong v[5] = { s.loaded, s.playing, s.sampleRate, s.position, s.length };
    jlongArray out = env->NewLongArray(5);
    env->SetLongArrayRegion(out, 0, 5, v);
    return out;
}

JNIEXPORT jstring JNICALL JNI_FN(takeExport)(JNIEnv* env, jclass, jstring dir, jstring outPath, jint format,
                                            jfloatArray gains)
{
    float g[3] = { 1.0f, 1.0f, 1.0f };
    env->GetFloatArrayRegion(gains, 0, std::min<jsize>(3, env->GetArrayLength(gains)), g);
    gJobProgress.store(0.0f);
    gJobCancel.store(false);
    return errOrNull(env, takefiles::exportMix(toString(env, dir), toString(env, outPath), format, g, &gJobProgress,
                                               &gJobCancel));
}

JNIEXPORT jstring JNICALL JNI_FN(takeWriteMidi)(JNIEnv* env, jclass, jstring dir, jstring outPath,
                                               jbyteArray table, jdouble bpm, jint rate)
{
    uint8_t t[128];
    env->GetByteArrayRegion(table, 0, 128, reinterpret_cast<jbyte*>(t));
    return errOrNull(env, takefiles::writeMidi(toString(env, dir), toString(env, outPath), t, bpm, rate));
}

JNIEXPORT jstring JNICALL JNI_FN(takeRerender)(JNIEnv* env, jclass, jstring dir, jstring outWav, jstring kitPath,
                                              jbyteArray table, jfloatArray fx, jstring impulsePath)
{
    unsigned char t[128];
    env->GetByteArrayRegion(table, 0, 128, reinterpret_cast<jbyte*>(t));
    float f[20] = {};
    f[16] = 1.0f;  // compressor mix, for callers that send fewer values
    f[19] = -1.0f; // limiter ceiling
    env->GetFloatArrayRegion(fx, 0, std::min<jsize>(20, env->GetArrayLength(fx)), f);
    uint8_t channels[128];
    engine().kitNoteChannels(channels);
    gJobProgress.store(0.0f);
    gJobCancel.store(false);
    return errOrNull(env, rerenderDrums(toString(env, dir), toString(env, outWav), toString(env, kitPath), t, f,
                                        toString(env, impulsePath), &gJobProgress, &gJobCancel, channels));
}

JNIEXPORT jfloat JNICALL JNI_FN(takeJobProgress)(JNIEnv*, jclass)
{
    return gJobProgress.load();
}

JNIEXPORT void JNICALL JNI_FN(takeJobCancel)(JNIEnv*, jclass)
{
    gJobCancel.store(true);
}

} // extern "C"
