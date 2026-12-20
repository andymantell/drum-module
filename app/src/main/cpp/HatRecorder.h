#pragma once

// Records the takes a hybrid hi-hat model asks for (HybridHat.h) by playing the
// loaded kit: each opening's note, with its pedal value, at each velocity of the
// recipe, one hit at a time, until the hat has rung out.
//
// The caller owns the synth for the duration (DrumEngine holds its synth lock,
// so the audio thread plays silence), has set it to the model's sample rate and
// switched it to freewheeling (so samples streamed from disk are read in full).
// Synth is sfz::Sfizz; a template so the host test can play a stand-in.

#include "HybridHat.h"

#include <algorithm>
#include <cmath>
#include <vector>

template <class Synth>
int recordHatTakes(Synth& synth, HybridHatModel& model, int stereoOutputs, int blockSize)
{
    const HybridHatModel::Recipe& recipe = model.recipe();
    const int sr = model.sampleRate();
    std::vector<std::vector<float>> store(size_t(stereoOutputs) * 2, std::vector<float>(size_t(blockSize)));
    std::vector<float*> bufs(size_t(stereoOutputs) * 2);
    for (size_t i = 0; i < bufs.size(); ++i)
        bufs[i] = store[i].data();
    std::vector<float> take;
    // Renders n frames; appends the sum of all outputs (only the hat sounds) when keep.
    auto run = [&](int n, bool keep, float* peakOut) {
        float peak = 0;
        while (n > 0) {
            const int k = std::min(n, blockSize);
            for (auto& s : store)
                std::fill(s.begin(), s.begin() + k, 0.0f);
            synth.renderBlock(bufs.data(), size_t(k), stereoOutputs);
            for (int i = 0; i < k; ++i) {
                float l = 0, r = 0;
                for (int o = 0; o < stereoOutputs; ++o) {
                    l += store[size_t(2 * o)][size_t(i)];
                    r += store[size_t(2 * o + 1)][size_t(i)];
                }
                peak = std::max(peak, std::max(std::fabs(l), std::fabs(r)));
                if (keep) {
                    take.push_back(l);
                    take.push_back(r);
                }
            }
            n -= k;
        }
        if (peakOut)
            *peakOut = peak;
    };
    model.clearRecordedTakes();
    int made = 0;
    const int maxFrames = int(recipe.maxSeconds * float(sr));
    const int chunk = sr / 10;
    for (size_t o = 0; o < recipe.openings.size(); ++o) {
        const auto& op = recipe.openings[o];
        for (int dyn = 0; dyn < 2; ++dyn)
            for (uint8_t vel : (dyn ? op.hard : op.soft)) {
                synth.allSoundOff();
                if (op.cc4 >= 0)
                    synth.cc(0, 4, op.cc4);
                run(sr * 35 / 100, false, nullptr); // let the pedal settle (controller smoothing, pedal noises)
                synth.allSoundOff();
                run(sr / 20, false, nullptr);
                take.clear();
                synth.noteOn(0, op.key, vel);
                float top = 0;
                for (int done = 0; done < maxFrames; done += chunk) {
                    float p = 0;
                    run(chunk, true, &p);
                    top = std::max(top, p);
                    if (done >= 3 * chunk && p < top * 1e-4f)
                        break; // rung out (80 dB down)
                }
                synth.noteOff(0, op.key, 0);
                const size_t before = size_t(model.takeCount());
                model.addRecordedTake(int(o), dyn, take.data(), take.size() / 2, vel);
                made += model.takeCount() > int(before) ? 1 : 0;
            }
    }
    synth.allSoundOff();
    run(sr / 20, false, nullptr);
    return made;
}
