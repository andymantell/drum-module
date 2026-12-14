#include "CymbalChoke.h"

// sfizz internals: the voice list and the region's off mode. Kept to this one
// file so the rest of the app only uses sfizz's public API.
#include "sfizz/Region.h"
#include "sfizz/Synth.h"
#include "sfizz/TriggerEvent.h"
#include "sfizz/Voice.h"
#include "sfizz/sfizz_private.hpp"

int chokeKitNotes(sfz::Sfizz& synth, const std::array<bool, 128>& kitNotes, float seconds)
{
    sfz::Synth& s = synth.handle()->synth;
    int choked = 0;
    const int n = s.getNumVoices();
    for (int i = 0; i < n; ++i) {
        // The voices live in the synth's (non-const) voice manager; sfizz only
        // exposes a const view of them.
        auto* voice = const_cast<sfz::Voice*>(s.getVoiceView(i));
        if (voice == nullptr || voice->offedOrFree())
            continue;
        const sfz::TriggerEvent& ev = voice->getTriggerEvent();
        if (ev.type != sfz::TriggerEventType::NoteOn || ev.number < 0 || ev.number > 127
            || !kitNotes[size_t(ev.number)])
            continue;
        auto* region = const_cast<sfz::Region*>(voice->getRegion());
        if (region == nullptr)
            continue;
        // Voice::off() takes its release time from the region's off mode.
        // Borrow it for this one call so the choke has a short, click-free
        // fade instead of the region's own (cymbal-length) release, then put
        // it back so the kit's own off_by behaviour is unchanged.
        const sfz::OffMode savedMode = region->offMode;
        const float savedTime = region->offTime;
        region->offMode = sfz::OffMode::time;
        region->offTime = seconds;
        voice->off(0, false);
        region->offMode = savedMode;
        region->offTime = savedTime;
        choked++;
    }
    return choked;
}
