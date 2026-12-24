#include "motion_gif.hpp"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <limits>
#include <numeric>
#include <stdexcept>

namespace motion {
namespace {
using Palette = std::array<Pixel, 255>;
using Bytes = std::vector<uint8_t>;
struct Bin {
    int count = 0;
    std::array<int64_t, 3> sum{};
    void add(Pixel color, int weight = 1) {
        count += weight;
        sum[0] += color.r * weight;
        sum[1] += color.g * weight;
        sum[2] += color.b * weight;
    }
    int mean(int axis) const { return int((sum[axis] + count / 2) / count); }
    Pixel color() const { return {uint8_t(mean(0)), uint8_t(mean(1)), uint8_t(mean(2))}; }
};

int nearest(Pixel p, const Palette& table, int size) {
    int best = 0, error = std::numeric_limits<int>::max();
    for (int i = 0; i < size; ++i) {
        const int dr = int(p.r) - table[i].r;
        const int dg = int(p.g) - table[i].g;
        const int db = int(p.b) - table[i].b;
        const int d = 2 * dr * dr + 3 * dg * dg + 2 * db * db;
        if (d < error) {
            error = d;
            best = i;
        }
    }
    return best;
}

struct Box {
    int start, end, axis = 0;
    double score = 0;
    Pixel center{};
};

Box measure(const std::vector<Bin>& bins, int start, int end) {
    Box box{start, end};
    Bin total;
    double square[3] = {};
    for (int i = start; i < end; ++i) {
        const auto& bin = bins[i];
        total.add(bin.color(), bin.count);
        for (int c = 0; c < 3; ++c)
            square[c] += double(bin.mean(c)) * bin.mean(c) * bin.count;
    }
    box.center = total.color();
    if (end - start < 2) return box;
    for (int c = 0; c < 3; ++c) {
        const double variance = square[c] - double(total.sum[c]) * total.sum[c] / total.count;
        const double score = variance * (c == 1 ? 1.5 : 1.0);
        if (score > box.score) {
            box.axis = c;
            box.score = score;
        }
    }
    return box;
}

// Fit one palette to the entire orbit. Per-frame quantization makes flat
// backgrounds visibly change color when a foreground object moves.
Palette paletteFor(const std::vector<Frame>& frames) {
    std::vector<Bin> bins(32 * 32 * 32);
    for (const auto& frame : frames) {
        for (auto p : frame)
            bins[((p.r >> 3) << 10) | ((p.g >> 3) << 5) | (p.b >> 3)].add(p);
    }
    bins.erase(std::remove_if(bins.begin(), bins.end(), [](const Bin& b) { return b.count == 0; }), bins.end());
    Palette table{};
    std::vector<Box> boxes{measure(bins, 0, int(bins.size()))};
    while (boxes.size() < table.size()) {
        auto it = std::max_element(boxes.begin(), boxes.end(), [](const Box& a, const Box& b) {
            return a.score < b.score;
        });
        if (it->score == 0) break;
        const auto box = *it;
        auto first = bins.begin() + box.start, last = bins.begin() + box.end;
        auto pivot = std::partition(first, last, [&](const Bin& bin) {
            const int channel[] = {box.center.r, box.center.g, box.center.b};
            return bin.mean(box.axis) < channel[box.axis];
        });
        if (pivot == first || pivot == last) {
            pivot = first + (last - first) / 2;
            std::nth_element(first, pivot, last, [&](const Bin& a, const Bin& b) {
                return a.mean(box.axis) < b.mean(box.axis);
            });
        }
        const int split = int(pivot - bins.begin());
        *it = measure(bins, box.start, split);
        boxes.push_back(measure(bins, split, box.end));
    }
    for (size_t i = 0; i < boxes.size(); ++i) table[i] = boxes[i].center;
    for (int pass = 0; pass < 3; ++pass) {
        std::array<Bin, 255> clusters{};
        for (const auto& bin : bins) {
            const Pixel color = bin.color();
            clusters[nearest(color, table, int(boxes.size()))].add(color, bin.count);
        }
        for (size_t i = 0; i < boxes.size(); ++i)
            if (clusters[i].count) table[i] = clusters[i].color();
    }
    std::fill(table.begin() + boxes.size(), table.end(), table[0]);
    return table;
}

Bytes indexedFrame(const Frame& frame, int width, const Palette& table, std::vector<int16_t>& mapping) {
    // Fixed screen-space thresholds avoid random temporal noise in gradients.
    static constexpr int pattern[4][4] = {{0,8,2,10}, {12,4,14,6}, {3,11,1,9}, {15,7,13,5}};
    Bytes result(frame.size());
    for (int i = 0; i < int(frame.size()); ++i) {
        const int bias = (pattern[(i / width) & 3][(i % width) & 3] - 8) / 2;
        auto channel = [bias](int value) { return std::clamp(value + bias, 0, 255) >> 2; };
        const int r = channel(frame[i].r), g = channel(frame[i].g), b = channel(frame[i].b);
        auto& index = mapping[(r << 12) | (g << 6) | b];
        if (index < 0) {
            Pixel p{uint8_t(r * 4 + 2), uint8_t(g * 4 + 2), uint8_t(b * 4 + 2)};
            index = int16_t(nearest(p, table, int(table.size())));
        }
        result[i] = uint8_t(index);
    }
    return result;
}

// GIF LZW packs the least significant bits first. The decoder learns each
// dictionary entry one code after the encoder, including at a width change.
Bytes compress(const Bytes& indices) {
    constexpr int clear = 256, stop = 257;
    int next = 258, width = 9, bits = 0;
    uint32_t buffer = 0;
    Bytes stream;
    stream.reserve(indices.size());
    auto emit = [&](int code) {
        buffer |= uint32_t(code) << bits;
        bits += width;
        while (bits >= 8) {
            stream.push_back(uint8_t(buffer));
            buffer >>= 8;
            bits -= 8;
        }
        if (next == (1 << width) && width < 12) ++width;
    };
    // Clear only touched slots when the 12-bit dictionary fills.
    std::vector<uint16_t> codes(4096 * 256);
    std::array<int, 4096> keys{};
    emit(clear);
    int prefix = indices.front();
    for (size_t i = 1; i < indices.size(); ++i) {
        const int key = prefix * 256 + indices[i];
        if (codes[key]) {
            prefix = codes[key];
            continue;
        }
        emit(prefix);
        if (next < 4096) {
            keys[next] = key;
            codes[key] = uint16_t(next++);
        } else {
            emit(clear);
            for (int k = 258; k < next; ++k) codes[keys[k]] = 0;
            next = 258;
            width = 9;
        }
        prefix = indices[i];
    }
    emit(prefix);
    emit(stop);
    if (bits) stream.push_back(uint8_t(buffer));
    return stream;
}

void little16(std::ostream& out, int value) {
    out.put(char(value & 255));
    out.put(char(value >> 8));
}
} // namespace

void writeLoop(const std::string& path, int width, int height, const std::vector<Frame>& views,
               const Progress& progress) {
    if (width <= 0 || height <= 0 || width > 1024 || height > 1024 || views.size() < 3 || views.size() > 33)
        throw std::runtime_error("Invalid motion dimensions");
    for (auto& frame : views)
        if (frame.size() != size_t(width * height)) throw std::runtime_error("Incomplete motion frame");
    const auto table = paletteFor(views);
    std::ofstream out(path, std::ios::binary);
    out.exceptions(std::ios::badbit | std::ios::failbit);
    out.write("GIF89a", 6);
    little16(out, width);
    little16(out, height);
    out.write("\xf7\0\0", 3);
    for (auto color : table) {
        out.put(char(color.r));
        out.put(char(color.g));
        out.put(char(color.b));
    }
    out.write("\0\0\0", 3);
    out.write("\x21\xff\x0bNETSCAPE2.0\x03\x01\0\0\0", 19);
    std::vector<int16_t> mapping(64 * 64 * 64, -1);
    std::vector<Bytes> indices;
    for (auto& view : views) {
        indices.push_back(indexedFrame(view, width, table, mapping));
        progress(76 + int(indices.size() * 8 / views.size()));
    }
    const int last = int(views.size()) - 1;
    int previous = -1;
    Bytes changed(width * height);
    for (int frame = 0; frame < 2 * last; ++frame) {
        const int phase = (frame + last / 2) % (2 * last);
        int index = std::min(phase, 2 * last - phase);
        const auto& current = indices[index];
        for (size_t i = 0; i < current.size(); ++i)
            changed[i] = previous >= 0 && current[i] == indices[previous][i] ? 255 : current[i];
        auto data = compress(changed);
        previous = index;
        progress(84 + (frame + 1) * 14 / (2 * last));
        out.write("\x21\xf9\x04\x05\x06\0\xff\0", 8);
        out.put(',');
        little16(out, 0);
        little16(out, 0);
        little16(out, width);
        little16(out, height);
        out.put(0);
        out.put(8);
        for (size_t i = 0; i < data.size(); i += 255) {
            const size_t length = std::min<size_t>(255, data.size() - i);
            out.put(char(length));
            out.write(reinterpret_cast<const char*>(data.data() + i), length);
        }
        out.put(0);
    }
    out.put(';');
    out.close();
    progress(99);
}
} // namespace motion
