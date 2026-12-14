#include "KitMixer.h"

#include <algorithm>
#include <cmath>

int KitMixer::channelForGmNote(int note)
{
    // Same pads and notes as the Play screen (PadStageView.PADS).
    switch (note) {
    case 35: case 36: return Kick;
    case 37: case 38: case 39: case 40: return Snare;
    case 48: case 50: return Tom1;
    case 45: case 47: return Tom2;
    case 41: case 43: return Floor;
    case 42: case 46: return HiHat;
    case 44: return Pedal;
    case 49: case 55: return Crash1;
    case 52: case 57: return Crash2;
    case 51: case 53: case 59: return Ride;
    default: return Other;
    }
}

int KitMixer::fxGroup(int channel)
{
    switch (channel) {
    case Kick: return DrumFx::Kick;
    case Snare: return DrumFx::Snare;
    case Tom1: case Tom2: case Floor: return DrumFx::Toms;
    case HiHat: case Pedal: case Crash1: case Crash2: case Ride: return DrumFx::Cymbals;
    default: return DrumFx::Other;
    }
}

KitMixer::KitMixer()
{
    for (int c = 0; c < kNumChannels; ++c) {
        gain_[size_t(c)].store(1.0f, std::memory_order_relaxed);
        pan_[size_t(c)].store(0.0f, std::memory_order_relaxed);
        mute_[size_t(c)].store(false, std::memory_order_relaxed);
        solo_[size_t(c)].store(false, std::memory_order_relaxed);
        peak_[size_t(c)].store(0.0f, std::memory_order_relaxed);
        nowL_[size_t(c)] = nowR_[size_t(c)] = 1.0f;
    }
}

void KitMixer::setChannel(int channel, float gain, float pan, bool mute, bool solo)
{
    if (channel < 0 || channel >= kNumChannels)
        return;
    const size_t c = size_t(channel);
    gain_[c].store(std::max(0.0f, std::min(gain, 4.0f)), std::memory_order_relaxed);
    pan_[c].store(std::max(-1.0f, std::min(pan, 1.0f)), std::memory_order_relaxed);
    mute_[c].store(mute, std::memory_order_relaxed);
    solo_[c].store(solo, std::memory_order_relaxed);
}

static int cleanDest(int dest)
{
    if (dest < 0)
        return KitMixer::kMain;
    const int ch = dest & 0xFF;
    if (ch >= KitMixer::kMaxOutputChannels)
        return KitMixer::kMain;
    return ch | (dest & KitMixer::kMono);
}

void KitMixer::setRoute(int channel, int dest, bool alsoMain)
{
    if (channel < 0 || channel >= kNumChannels)
        return;
    route_[size_t(channel)].alsoMain.store(alsoMain, std::memory_order_relaxed);
    route_[size_t(channel)].dest.store(cleanDest(dest), std::memory_order_relaxed);
}

void KitMixer::setSourceRoute(int source, int dest, bool alsoMain)
{
    if (source < 0 || source >= kNumSources)
        return;
    sourceRoute_[size_t(source)].alsoMain.store(alsoMain, std::memory_order_relaxed);
    sourceRoute_[size_t(source)].dest.store(cleanDest(dest), std::memory_order_relaxed);
}

void KitMixer::setMainOutput(int firstChannel)
{
    mainFirst_.store(std::max(0, std::min(firstChannel, kMaxOutputChannels - 2)), std::memory_order_relaxed);
}

float KitMixer::takePeak(int channel)
{
    if (channel < 0 || channel >= kNumChannels)
        return 0.0f;
    return peak_[size_t(channel)].exchange(0.0f, std::memory_order_relaxed);
}

int KitMixer::channelsNeeded() const
{
    int need = mainFirst_.load(std::memory_order_relaxed) + 2;
    auto consider = [&](const Route& r) {
        const int d = r.dest.load(std::memory_order_relaxed);
        if (d == kMain)
            return;
        need = std::max(need, (d & 0xFF) + ((d & kMono) ? 1 : 2));
    };
    for (const auto& r : route_)
        consider(r);
    for (const auto& r : sourceRoute_)
        consider(r);
    return need;
}

int KitMixer::mainChannel(int channels) const
{
    const int m = mainFirst_.load(std::memory_order_relaxed);
    return m + 2 <= channels ? m : 0;
}

KitMixer::Resolved KitMixer::resolve(const Route& r, int channels) const
{
    Resolved out;
    const int d = r.dest.load(std::memory_order_relaxed);
    if (d == kMain)
        return out;
    const int first = d & 0xFF;
    const bool mono = (d & kMono) != 0;
    if (first + (mono ? 1 : 2) > channels)
        return out; // the interface doesn't have it (e.g. phone audio): main only
    out.first = first;
    out.mono = mono;
    out.main = r.alsoMain.load(std::memory_order_relaxed);
    return out;
}

void KitMixer::addTo(const float* l, const float* r, int stride, int n, float* out, int channels, int first,
                     bool mono)
{
    float* p = out + first;
    if (mono || channels < 2 || first + 1 >= channels) {
        for (int i = 0; i < n; ++i, p += channels)
            *p += 0.5f * (l[size_t(i) * size_t(stride)] + r[size_t(i) * size_t(stride)]);
    } else {
        for (int i = 0; i < n; ++i, p += channels) {
            p[0] += l[size_t(i) * size_t(stride)];
            p[1] += r[size_t(i) * size_t(stride)];
        }
    }
}

void KitMixer::addMain(const float* l, const float* r, int n, float* out, int channels) const
{
    if (channels <= 0)
        return;
    addTo(l, r, 1, n, out, channels, mainChannel(channels), false);
}

void KitMixer::routeSource(int source, const float* stereo, int n, float* out, int channels) const
{
    if (source < 0 || source >= kNumSources || channels <= 0)
        return;
    const Resolved rs = resolve(sourceRoute_[size_t(source)], channels);
    if (rs.main)
        addTo(stereo, stereo + 1, 2, n, out, channels, mainChannel(channels), false);
    if (rs.first >= 0)
        addTo(stereo, stereo + 1, 2, n, out, channels, rs.first, rs.mono);
}

void KitMixer::setChannelComp(int channel, bool on, float thresholdDb, float ratio, float attackMs, float releaseMs,
                              float makeupDb)
{
    if (channel < 0 || channel >= kNumChannels)
        return;
    comp_[size_t(channel)].set(on, thresholdDb, ratio, attackMs, releaseMs, makeupDb);
}

float KitMixer::takeChannelGainReduction(int channel)
{
    if (channel < 0 || channel >= kNumChannels)
        return 0.0f;
    return comp_[size_t(channel)].takeGainReductionDb();
}

void KitMixer::mixPads(const float* const* padL, const float* const* padR, int n, float* const* groupL,
                       float* const* groupR, float* out, int channels, int sampleRate)
{
    n = std::max(0, std::min(n, kMaxBlock));
    for (int g = 0; g < DrumFx::kNumGroups; ++g) {
        std::fill(groupL[g], groupL[g] + n, 0.0f);
        std::fill(groupR[g], groupR[g] + n, 0.0f);
    }
    bool anySolo = false;
    for (const auto& s : solo_)
        anySolo = anySolo || s.load(std::memory_order_relaxed);

    for (int c = 0; c < kNumChannels; ++c) {
        const size_t ci = size_t(c);
        const bool on = !mute_[ci].load(std::memory_order_relaxed)
            && (!anySolo || solo_[ci].load(std::memory_order_relaxed));
        const float g = on ? gain_[ci].load(std::memory_order_relaxed) : 0.0f;
        const float pan = pan_[ci].load(std::memory_order_relaxed);
        // Balance law: the centre leaves both sides at unity; turning one
        // way fades the other side out.
        const float tl = g * (pan > 0.0f ? 1.0f - pan : 1.0f);
        const float tr = g * (pan < 0.0f ? 1.0f + pan : 1.0f);
        const float sl = nowL_[ci], sr = nowR_[ci];
        nowL_[ci] = tl;
        nowR_[ci] = tr;
        if (sl == 0.0f && sr == 0.0f && tl == 0.0f && tr == 0.0f)
            continue; // silent all block: skip the work
        const float stepL = (tl - sl) / float(std::max(1, n));
        const float stepR = (tr - sr) / float(std::max(1, n));
        const float* inL = padL[c];
        const float* inR = padR[c];
        Compressor& comp = comp_[ci];
        if (comp.active()) {
            comp.process(inL, inR, compL_.data(), compR_.data(), n, sampleRate);
            inL = compL_.data();
            inR = compR_.data();
        }
        float peak = 0.0f;
        float gl = sl, gr = sr;
        for (int i = 0; i < n; ++i) {
            gl += stepL;
            gr += stepR;
            const float l = inL[i] * gl, r = inR[i] * gr;
            tmpL_[size_t(i)] = l;
            tmpR_[size_t(i)] = r;
            peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
        }
        if (peak > peak_[ci].load(std::memory_order_relaxed))
            peak_[ci].store(peak, std::memory_order_relaxed);

        const Resolved rs = resolve(route_[ci], channels);
        if (rs.main) {
            const int grp = fxGroup(c);
            float* dl = groupL[grp];
            float* dr = groupR[grp];
            for (int i = 0; i < n; ++i) {
                dl[i] += tmpL_[size_t(i)];
                dr[i] += tmpR_[size_t(i)];
            }
        }
        if (rs.first >= 0)
            addTo(tmpL_.data(), tmpR_.data(), 1, n, out, channels, rs.first, rs.mono);
    }
}
