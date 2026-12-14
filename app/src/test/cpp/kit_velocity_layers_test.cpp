// Checks KitVelocityLayers against a real sfizz build (not in run.sh: like
// sfz_group_routing_test it needs sfizz f9336e5 built for the host first, and
// -DNDEBUG -DSFIZZ_MIDI_CC_COUNT=512 to match the library's Region layout).
#include "KitVelocityLayers.h"
#include <sfizz.hpp>
#include <cstdio>
#include <string>

static int fails = 0;
#define CHECK(c, ...) do { if (!(c)) { printf("FAIL %d: ", __LINE__); printf(__VA_ARGS__); printf("\n"); ++fails; } } while (0)

static std::string str(const std::vector<uint8_t>& v) {
    std::string s;
    for (uint8_t x : v) s += std::to_string(x) + " ";
    return s;
}

int main() {
    sfz::Sfizz s;
    // Snare 38: 4 layers like DrumGizmo's; kick 36: one region, no lovel;
    // hi-hat 42: release sample must not count; FX placeholder must not count.
    const char* text =
        "<region> sample=*silence lokey=0 hikey=0 lovel=1 hivel=1 volume=-144 output=4\n"
        "<group> key=38\n"
        "<region> sample=*sine lovel=1 hivel=31\n"
        "<region> sample=*sine lovel=32 hivel=63\n"
        "<region> sample=*sine lovel=64 hivel=95\n"
        "<region> sample=*sine lovel=96 hivel=127\n"
        "<region> sample=*sine lovel=96 hivel=127 seq_position=2\n"
        "<group> key=36\n<region> sample=*sine\n"
        "<group> key=42\n<region> sample=*sine lovel=1 hivel=60\n<region> sample=*sine lovel=61\n"
        "<region> sample=*sine trigger=release lovel=30\n"
        "<group> lokey=45 hikey=47\n<region> sample=*sine hivel=50\n<region> sample=*sine lovel=51\n";
    CHECK(s.loadSfzString("/tmp/test.sfz", text), "load");
    auto l = velocityLayersByKey(s);
    CHECK(str(l[38]) == "1 32 64 96 ", "snare %s", str(l[38]).c_str());
    CHECK(str(l[36]) == "1 ", "kick %s", str(l[36]).c_str());
    CHECK(str(l[42]) == "1 61 ", "hh %s", str(l[42]).c_str());
    CHECK(str(l[46]) == "1 51 ", "tom range %s", str(l[46]).c_str());
    CHECK(l[0].empty(), "placeholder key 0 %s", str(l[0]).c_str());
    CHECK(l[50].empty(), "empty key");
    printf(fails ? "%d FAILED\n" : "kit_velocity_layers_test OK\n", fails);
    return fails ? 1 : 0;
}
