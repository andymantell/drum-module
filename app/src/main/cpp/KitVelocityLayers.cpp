#include "KitVelocityLayers.h"

#include "sfizz/Region.h"
#include "sfizz/Synth.h"
#include "sfizz/sfizz_private.hpp"

#include <algorithm>
#include <cmath>

std::array<std::vector<uint8_t>, 128> velocityLayersByKey(sfz::Sfizz& synth)
{
    std::array<std::vector<uint8_t>, 128> out;
    sfz::Synth& s = synth.handle()->synth;
    const int n = s.getNumRegions();
    for (int i = 0; i < n; ++i) {
        const sfz::Region* r = s.getRegionView(i);
        if (!r || r->isRelease())
            continue;
        // sfizz keeps velocities normalised to 0..1 (value / 127).
        const float lo = r->velocityRange.getStart();
        const float hi = r->velocityRange.getEnd();
        if (hi <= 0.0f || lo > hi)
            continue;
        // The FX placeholder region (key 0, lovel=hivel=1, silent) is not a layer.
        if (r->volume <= -100.0f)
            continue;
        const int lovel = std::clamp(int(std::lround(lo * 127.0f)), 1, 127);
        const int k0 = std::clamp(int(r->keyRange.getStart()), 0, 127);
        const int k1 = std::clamp(int(r->keyRange.getEnd()), 0, 127);
        for (int k = k0; k <= k1; ++k)
            out[size_t(k)].push_back(uint8_t(lovel));
    }
    for (auto& v : out) {
        std::sort(v.begin(), v.end());
        v.erase(std::unique(v.begin(), v.end()), v.end());
    }
    return out;
}
