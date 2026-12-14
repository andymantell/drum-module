#include "FlacEncoder.h"

#include <algorithm>
#include <cstring>

namespace {

uint8_t crc8(const uint8_t* p, size_t n)
{
    uint8_t c = 0;
    for (size_t i = 0; i < n; ++i) {
        c ^= p[i];
        for (int b = 0; b < 8; ++b)
            c = uint8_t((c & 0x80) ? (c << 1) ^ 0x07 : c << 1);
    }
    return c;
}

uint16_t crc16(const uint8_t* p, size_t n)
{
    uint16_t c = 0;
    for (size_t i = 0; i < n; ++i) {
        c ^= uint16_t(p[i]) << 8;
        for (int b = 0; b < 8; ++b)
            c = uint16_t((c & 0x8000) ? (c << 1) ^ 0x8005 : c << 1);
    }
    return c;
}

} // namespace

// MSB-first bit writer into a byte vector.
class BitWriter {
public:
    explicit BitWriter(std::vector<uint8_t>& out) : out_(out) {}
    void put(uint64_t v, int bits)
    {
        // bits <= 32 per call
        for (int i = bits - 1; i >= 0; --i) {
            acc_ = uint8_t(acc_ << 1 | ((v >> i) & 1));
            if (++n_ == 8) {
                out_.push_back(acc_);
                acc_ = 0;
                n_ = 0;
            }
        }
    }
    void putSigned(int64_t v, int bits) { put(uint64_t(v) & ((bits == 64) ? ~0ull : ((1ull << bits) - 1)), bits); }
    void unary(uint32_t zeros)
    {
        // `zeros` 0 bits then a 1.
        while (zeros >= 32) {
            put(0, 32);
            zeros -= 32;
        }
        put(1, int(zeros) + 1);
    }
    void align()
    {
        if (n_)
            put(0, 8 - n_);
    }

private:
    std::vector<uint8_t>& out_;
    uint8_t acc_ = 0;
    int n_ = 0;
};

FlacEncoder::~FlacEncoder()
{
    if (f_)
        std::fclose(f_);
}

bool FlacEncoder::open(const std::string& path, int sampleRate, int channels, int bits)
{
    if (f_)
        std::fclose(f_);
    f_ = std::fopen(path.c_str(), "wb");
    if (!f_)
        return false;
    rate_ = sampleRate;
    channels_ = std::max(1, std::min(2, channels));
    bits_ = bits == 16 ? 16 : 24;
    totalFrames_ = 0;
    frameNumber_ = 0;
    minFrameBytes_ = 0xFFFFFF;
    maxFrameBytes_ = 0;
    ok_ = true;
    pending_.assign(size_t(kBlockSize) * size_t(channels_), 0);
    pendingFrames_ = 0;
    for (auto& c : ch_)
        c.assign(kBlockSize, 0);
    // Placeholder header; rewritten by finish().
    uint8_t zero[42] = {};
    ok_ = std::fwrite(zero, 1, sizeof(zero), f_) == sizeof(zero);
    return ok_;
}

bool FlacEncoder::write(const int32_t* x, int frames)
{
    if (!f_)
        return false;
    while (frames > 0) {
        const int n = std::min(frames, kBlockSize - pendingFrames_);
        std::memcpy(pending_.data() + size_t(pendingFrames_) * size_t(channels_), x,
                    sizeof(int32_t) * size_t(n) * size_t(channels_));
        pendingFrames_ += n;
        x += size_t(n) * size_t(channels_);
        frames -= n;
        if (pendingFrames_ == kBlockSize) {
            encodeFrame(kBlockSize);
            pendingFrames_ = 0;
        }
    }
    return ok_;
}

bool FlacEncoder::finish()
{
    if (!f_)
        return false;
    if (pendingFrames_ > 0)
        encodeFrame(pendingFrames_);
    pendingFrames_ = 0;

    // "fLaC" + STREAMINFO (last metadata block).
    std::vector<uint8_t> h;
    h.insert(h.end(), { 'f', 'L', 'a', 'C', 0x80, 0, 0, 34 });
    BitWriter bw(h);
    bw.put(kBlockSize, 16); // fixed block size (the last block may be shorter)
    bw.put(kBlockSize, 16);
    bw.put(maxFrameBytes_ ? minFrameBytes_ : 0, 24);
    bw.put(maxFrameBytes_, 24);
    bw.put(uint32_t(rate_), 20);
    bw.put(uint32_t(channels_ - 1), 3);
    bw.put(uint32_t(bits_ - 1), 5);
    bw.put(uint32_t(totalFrames_ >> 32) & 0xF, 4);
    bw.put(uint32_t(totalFrames_ & 0xFFFFFFFFu), 32);
    for (int i = 0; i < 4; ++i)
        bw.put(0, 32); // MD5 not computed
    std::fflush(f_);
    std::fseek(f_, 0, SEEK_SET);
    if (std::fwrite(h.data(), 1, h.size(), f_) != h.size())
        ok_ = false;
    if (std::fclose(f_) != 0)
        ok_ = false;
    f_ = nullptr;
    return ok_;
}

namespace {

// Bits needed to Rice-code `n` residuals with parameter k, given the sum of
// their zigzag-folded values (an estimate used to pick k; exact cost below).
int bestRiceParam(uint64_t sum, int n)
{
    if (n <= 0)
        return 0;
    int k = 0;
    while (k < 30 && (uint64_t(n) << (k + 1)) < sum)
        ++k;
    return k;
}

inline uint32_t fold(int64_t r) { return uint32_t(r >= 0 ? uint64_t(r) << 1 : (uint64_t(-r) << 1) - 1); }

// Exact cost (bits) of coding u[from, to) with parameter k.
uint64_t riceCost(const uint32_t* u, int n, int k)
{
    uint64_t bits = uint64_t(n) * uint64_t(k + 1);
    for (int i = 0; i < n; ++i)
        bits += u[i] >> k;
    return bits;
}

struct PartitionPlan {
    int order = 0;
    std::vector<int> params;
    uint64_t bits = ~0ull;
};

// Picks the partition order (0..6) and per-partition Rice parameters for the
// residual of a fixed predictor of `predOrder` over n samples.
PartitionPlan planPartitions(const uint32_t* u, int n, int predOrder)
{
    PartitionPlan best;
    for (int po = 0; po <= 6; ++po) {
        const int parts = 1 << po;
        if (n % parts != 0)
            break;
        const int len = n / parts;
        if (len <= predOrder)
            break;
        PartitionPlan p;
        p.order = po;
        p.bits = 2 + 4;
        const uint32_t* q = u;
        bool escape = false;
        for (int i = 0; i < parts; ++i) {
            const int cnt = i == 0 ? len - predOrder : len;
            uint64_t sum = 0;
            for (int j = 0; j < cnt; ++j)
                sum += q[j];
            int k = bestRiceParam(sum, cnt);
            uint64_t c = riceCost(q, cnt, k);
            for (int dk = -1; dk <= 1; dk += 2) {
                const int k2 = k + dk;
                if (k2 < 0 || k2 > 30)
                    continue;
                const uint64_t c2 = riceCost(q, cnt, k2);
                if (c2 < c) {
                    c = c2;
                    k = k2;
                }
            }
            if (k > 30)
                escape = true;
            p.params.push_back(k);
            p.bits += 5 + c; // 5-bit parameter (RICE2 coding method)
            q += cnt;
        }
        if (escape)
            continue;
        if (p.bits < best.bits)
            best = p;
    }
    return best;
}

} // namespace

void FlacEncoder::writeSubframe(BitWriter& bw, const int32_t* x, int n, int bps)
{
    // Constant?
    bool constant = true;
    for (int i = 1; i < n && constant; ++i)
        constant = x[i] == x[0];
    if (constant) {
        bw.put(0, 1);
        bw.put(0x00, 6);
        bw.put(0, 1);
        bw.putSigned(x[0], bps);
        return;
    }

    // Fixed predictors 0..4: residuals by repeated differencing.
    std::vector<uint32_t> folded[5];
    int bestOrder = -1;
    PartitionPlan bestPlan;
    uint64_t bestBits = uint64_t(n) * uint64_t(bps); // verbatim
    for (int order = 0; order <= 4 && order < n; ++order) {
        std::vector<uint32_t>& u = folded[order];
        u.resize(size_t(n - order));
        for (int i = order; i < n; ++i) {
            int64_t r;
            switch (order) {
            case 0: r = x[i]; break;
            case 1: r = int64_t(x[i]) - x[i - 1]; break;
            case 2: r = int64_t(x[i]) - 2 * int64_t(x[i - 1]) + x[i - 2]; break;
            case 3: r = int64_t(x[i]) - 3 * int64_t(x[i - 1]) + 3 * int64_t(x[i - 2]) - x[i - 3]; break;
            default: r = int64_t(x[i]) - 4 * int64_t(x[i - 1]) + 6 * int64_t(x[i - 2]) - 4 * int64_t(x[i - 3]) + x[i - 4]; break;
            }
            // Residuals must fit in 32 bits signed for decoders.
            if (r > INT32_MAX || r < INT32_MIN) {
                u.clear();
                break;
            }
            u[size_t(i - order)] = fold(r);
        }
        if (u.empty() && n - order > 0)
            continue;
        PartitionPlan plan = planPartitions(u.data(), n, order);
        if (plan.params.empty())
            continue;
        const uint64_t bits = uint64_t(order) * uint64_t(bps) + plan.bits;
        if (bits < bestBits) {
            bestBits = bits;
            bestOrder = order;
            bestPlan = plan;
        }
    }

    if (bestOrder < 0) {
        bw.put(0, 1);
        bw.put(0x01, 6); // verbatim
        bw.put(0, 1);
        for (int i = 0; i < n; ++i)
            bw.putSigned(x[i], bps);
        return;
    }

    bw.put(0, 1);
    bw.put(0x08 | uint32_t(bestOrder), 6);
    bw.put(0, 1);
    for (int i = 0; i < bestOrder; ++i)
        bw.putSigned(x[i], bps);
    bw.put(1, 2); // RICE2: 5-bit parameters
    bw.put(uint32_t(bestPlan.order), 4);
    const uint32_t* u = folded[bestOrder].data();
    const int parts = 1 << bestPlan.order;
    const int len = n / parts;
    for (int p = 0; p < parts; ++p) {
        const int cnt = p == 0 ? len - bestOrder : len;
        const int k = bestPlan.params[size_t(p)];
        bw.put(uint32_t(k), 5);
        for (int j = 0; j < cnt; ++j) {
            bw.unary(u[j] >> k);
            if (k)
                bw.put(u[j] & ((1u << k) - 1), k);
        }
        u += cnt;
    }
}

void FlacEncoder::encodeFrame(int n)
{
    frame_.clear();
    BitWriter bw(frame_);

    // Split channels; for stereo also mid and side.
    for (int i = 0; i < n; ++i) {
        const int32_t l = pending_[size_t(i) * size_t(channels_)];
        ch_[0][size_t(i)] = l;
        if (channels_ == 2) {
            const int32_t r = pending_[size_t(i) * 2 + 1];
            ch_[1][size_t(i)] = r;
            ch_[2][size_t(i)] = (l + r) >> 1; // mid
            ch_[3][size_t(i)] = l - r;        // side
        }
    }

    // Stereo mode by estimated cost: crude per-channel cost via the sum of
    // absolute 2nd-order residuals (cheap, and good enough to choose).
    int assignment = channels_ - 1; // independent
    if (channels_ == 2) {
        uint64_t cost[4] = {};
        for (int c = 0; c < 4; ++c)
            for (int i = 2; i < n; ++i) {
                const int64_t r = int64_t(ch_[c][size_t(i)]) - 2 * int64_t(ch_[c][size_t(i - 1)]) + ch_[c][size_t(i - 2)];
                cost[c] += uint64_t(r < 0 ? -r : r);
            }
        const uint64_t lr = cost[0] + cost[1], ls = cost[0] + cost[3], rs = cost[1] + cost[3], ms = cost[2] + cost[3];
        const uint64_t m = std::min(std::min(lr, ls), std::min(rs, ms));
        if (m == lr) assignment = 1;
        else if (m == ms) assignment = 10;
        else if (m == ls) assignment = 8;
        else assignment = 9;
    }

    // Frame header.
    bw.put(0x3FFE, 14); // sync
    bw.put(0, 1);
    bw.put(0, 1); // fixed block size
    const bool fullBlock = n == kBlockSize;
    bw.put(fullBlock ? 0xC : 0x7, 4); // 4096, or 16-bit (n-1) at the end
    bw.put(0, 4);                     // sample rate from STREAMINFO
    bw.put(uint32_t(assignment), 4);
    bw.put(bits_ == 16 ? 0x4 : 0x6, 3);
    bw.put(0, 1);
    // Frame number, UTF-8 style.
    {
        const uint32_t v = frameNumber_;
        if (v < 0x80) {
            bw.put(v, 8);
        } else {
            int extra = v < 0x800 ? 1 : v < 0x10000 ? 2 : v < 0x200000 ? 3 : v < 0x4000000 ? 4 : 5;
            const uint32_t lead = (0xFF00u >> (extra + 1)) & 0xFF;
            bw.put(lead | (v >> (6 * extra)), 8);
            for (int i = extra - 1; i >= 0; --i)
                bw.put(0x80 | ((v >> (6 * i)) & 0x3F), 8);
        }
    }
    if (!fullBlock)
        bw.put(uint32_t(n - 1), 16);
    bw.align();
    frame_.push_back(crc8(frame_.data(), frame_.size()));
    BitWriter body(frame_);

    // Subframes.
    if (channels_ == 1) {
        writeSubframe(body, ch_[0].data(), n, bits_);
    } else {
        switch (assignment) {
        case 1:
            writeSubframe(body, ch_[0].data(), n, bits_);
            writeSubframe(body, ch_[1].data(), n, bits_);
            break;
        case 8: // left, side
            writeSubframe(body, ch_[0].data(), n, bits_);
            writeSubframe(body, ch_[3].data(), n, bits_ + 1);
            break;
        case 9: // side, right
            writeSubframe(body, ch_[3].data(), n, bits_ + 1);
            writeSubframe(body, ch_[1].data(), n, bits_);
            break;
        default: // mid, side
            writeSubframe(body, ch_[2].data(), n, bits_);
            writeSubframe(body, ch_[3].data(), n, bits_ + 1);
            break;
        }
    }
    body.align();
    const uint16_t c = crc16(frame_.data(), frame_.size());
    frame_.push_back(uint8_t(c >> 8));
    frame_.push_back(uint8_t(c));

    if (std::fwrite(frame_.data(), 1, frame_.size(), f_) != frame_.size())
        ok_ = false;
    minFrameBytes_ = std::min<uint32_t>(minFrameBytes_, uint32_t(frame_.size()));
    maxFrameBytes_ = std::max<uint32_t>(maxFrameBytes_, uint32_t(frame_.size()));
    totalFrames_ += uint64_t(n);
    ++frameNumber_;
}
