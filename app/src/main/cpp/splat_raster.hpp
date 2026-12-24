#pragma once
#include "refine.hpp"
#include <algorithm>
#include <cmath>
#include <numeric>

// Keep the source-view footprint, ordering and compositing rule identical for
// the color solver and the residual used to place detail points.
inline std::vector<int> frontToBack(const std::vector<Projected>& splats) {
    std::vector<int> indices(splats.size());
    std::iota(indices.begin(), indices.end(), 0);
    std::stable_sort(indices.begin(), indices.end(),
                     [&](int a, int b) { return splats[a].z < splats[b].z; });
    return indices;
}

template<class Visit>
inline void rasterize(const Projected& p, int w, int h, std::vector<float>& trans, Visit visit) {
    const float det = p.a * p.c - p.b * p.b;
    if (!(det > 0) || !std::isfinite(det) || !(p.z > 0)) return;
    const float ia = p.c / det, ib = -p.b / det, ic = p.a / det;
    const float rx = 3 * std::sqrt(p.a), ry = 3 * std::sqrt(p.c);
    // Clamp before converting to int, including ellipses projected off-image.
    auto lo = [](float v, int n) { return int(std::clamp(std::floor(v), 0.f, float(n))); };
    auto hi = [](float v, int n) { return int(std::clamp(std::ceil(v), -1.f, float(n-1))); };
    const int x0 = lo(p.u-rx, w), x1 = hi(p.u+rx, w);
    const int y0 = lo(p.v-ry, h), y1 = hi(p.v+ry, h);
    for (int y = y0; y <= y1; ++y) for (int x = x0; x <= x1; ++x) {
        const int i = y*w + x;
        if (trans[i] < .0001f) continue;
        const float dx = x - p.u, dy = y - p.v;
        const float q = ia*dx*dx + 2*ib*dx*dy + ic*dy*dy;
        if (q > 9) continue;
        const float alpha = std::min(.99f, p.opacity * std::exp(-.5f*q));
        if (alpha < 1.f/255) continue;
        const float weight = alpha * trans[i];
        trans[i] *= 1-alpha;
        visit(i, weight);
    }
}
