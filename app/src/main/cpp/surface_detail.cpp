#include "surface_detail.hpp"
#include "splat_raster.hpp"
#include <array>
#include <functional>
#include <utility>

namespace detail {
namespace {
struct Pixel {
    float r{}, g{}, b{};
    float peak{}, depth{}, disparity{}, squared{};
};

// Treat depth uncertainty as lateral motion in source pixels. A color sample
// from a silhouette would otherwise move with the wrong surface in side views.
bool reliable(const std::vector<Pixel>& view, int i, int w, float coverage, float baseline) {
    constexpr float tolerance = 1.8f;
    const Pixel& p = view[i];
    if (p.peak < .10f || coverage < .8f) return false;
    const float mean = p.disparity / coverage;
    const float variance = p.squared / coverage - mean * mean;
    if (!std::isfinite(variance) || variance > tolerance*tolerance) return false;
    const float shift = baseline / p.depth;
    for (int j : {i-2, i+2, i-2*w, i+2*w, i-w-1, i-w+1, i+w-1, i+w+1}) {
        const float depth = view[j].depth;
        if (depth <= 0 || std::abs(shift - baseline / depth) > 1.5f*tolerance) return false;
    }
    return true;
}

void append(std::vector<float>& rows, const std::vector<float>& rgb,
            const std::vector<float>& luma, int i, int w, const float* k, float depth) {
    // Orient the long axis along the local edge, using the 3x3 structure tensor.
    float xx = 0, yy = 0, xy = 0;
    for (int dy = -1; dy <= 1; ++dy) for (int dx = -1; dx <= 1; ++dx) {
        const int j = i + dy*w + dx;
        const float gx = luma[j+1] - luma[j-1], gy = luma[j+w] - luma[j-w];
        xx += gx*gx;
        yy += gy*gy;
        xy += gx*gy;
    }
    const float angle = .5f * std::atan2(2*xy, xx-yy);
    const float coherence = std::hypot(2*xy, xx-yy) / (xx + yy + .001f);
    const float z = depth * .997f; // Sit just in front of the supporting surface.
    const float scale = z / std::sqrt(k[0]*k[1]);
    std::array<float, 14> row{
        (i%w - k[2])*z/k[0], (i/w - k[3])*z/k[1], z,
        0, 0, 0, 1.8f, std::log(scale*.275f), std::log(scale*(.52f + coherence*.68f)),
        std::log(scale*.28f), std::cos(angle*.5f), 0, 0, std::sin(angle*.5f)
    };
    for (int c = 0; c < 3; ++c) row[3+c] = (rgb[3*i+c]-.5f) / .28209479177387814f;
    rows.insert(rows.end(), row.begin(), row.end());
}
} // namespace

int budget(const std::vector<float>& edgeStrength) {
    const auto textured = std::count_if(edgeStrength.begin(), edgeStrength.end(),
                                        [](float strength) { return strength > .04f; });
    return std::min({64000, int(edgeStrength.size()/8), int(textured/4)});
}

void add(std::vector<float>& rows, const std::vector<float>& rgb, int w, int h,
         const float* k, float lateralOffset, int amount) {
    if (amount <= 0 || w < 7 || h < 7) return;
    const float baseline = k[0] * lateralOffset;
    std::vector<Pixel> view(w*h);
    std::vector<float> trans(w*h, 1.f);
    {
        const auto splats = project(rows.data(), int(rows.size()/14), k);
        for (int id : frontToBack(splats)) {
            const auto& p = splats[id];
            const float disparity = baseline / p.z;
            rasterize(p, w, h, trans, [&](int i, float weight) {
                Pixel& v = view[i];
                v.r += weight*p.r;
                v.g += weight*p.g;
                v.b += weight*p.blue;
                v.disparity += weight*disparity;
                v.squared += weight*disparity*disparity;
                if (weight > v.peak) {
                    v.peak = weight;
                    v.depth = p.z;
                }
            });
        }
    }
    std::vector<float> luma(w*h);
    for (int i = 0; i < w*h; ++i)
        luma[i] = .21f*rgb[i*3] + .72f*rgb[i*3+1] + .07f*rgb[i*3+2];

    // Spend the available points on visible residuals and fine texture. Never
    // force new points onto a flat surface just to hit the nominal point cap.
    std::vector<std::pair<float,int>> ranked;
    ranked.reserve(w*h/3);
    for (int y = 3; y < h-3; ++y) for (int x = 3; x < w-3; ++x) {
        const int i = y*w + x;
        const Pixel& v = view[i];
        const float r = rgb[i*3]-v.r, g = rgb[i*3+1]-v.g, b = rgb[i*3+2]-v.b;
        const float residual = std::sqrt(.25f*r*r + .5f*g*g + .25f*b*b);
        const float texture = std::abs(luma[i] - .25f*(luma[i-1]+luma[i+1]+luma[i-w]+luma[i+w]));
        const float score = residual + .35f*texture;
        if (score >= .01f && reliable(view, i, w, 1-trans[i], baseline)) ranked.emplace_back(score, i);
    }
    // Each selected point can suppress at most five candidates, itself included.
    // Pixel index is a deterministic tie-breaker on different CPU architectures.
    const size_t limit = size_t(amount)*5;
    if (ranked.size() > limit) {
        std::nth_element(ranked.begin(), ranked.begin()+limit, ranked.end(), std::greater<>());
        ranked.resize(limit);
    }
    std::sort(ranked.begin(), ranked.end(), std::greater<>());
    rows.reserve(rows.size() + size_t(amount)*14);
    std::vector<bool> taken(w*h);
    for (auto [score, i] : ranked) {
        if (taken[i]) continue;
        append(rows, rgb, luma, i, w, k, view[i].depth);
        for (int j : {i, i-w, i+w, i-1, i+1}) taken[j] = true;
        if (--amount == 0) break;
    }
}
} // namespace detail
