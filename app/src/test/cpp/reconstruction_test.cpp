// Host-only regression tests. Compile against the app's native sources (README).
#include "refine.hpp"
#include "splat_raster.hpp"
#include "surface_detail.hpp"
#include <array>
#include <cassert>
#include <cmath>
#include <iostream>
#include <set>
#include <stdexcept>

namespace {
constexpr int w = 80, h = 60;
constexpr float camera[]{100.f,100.f,39.5f,29.5f};

std::vector<float> twoSurfaces() {
    std::vector<float> rows;
    for (int y = 0; y < h; y += 2) for (int x = 0; x < w; x += 2) {
        const float z = x < w/2 ? 1.f : 5.f;
        const float scale = std::log(1.15f*z/camera[0]);
        std::array<float,14> p{(x-camera[2])*z/camera[0], (y-camera[3])*z/camera[1], z,
                               0,0,0, 3.f, scale,scale,scale, 1,0,0,0};
        rows.insert(rows.end(),p.begin(),p.end());
    }
    return rows;
}

double error(const std::vector<Projected>& splats, const std::vector<float>& colors,
             const std::vector<float>& target) {
    std::vector<float> t(w*h,1.f), rgb(w*h*3);
    for (int id : frontToBack(splats)) {
        rasterize(splats[id], w, h, t, [&](int i, float weight) {
            for (int c = 0; c < 3; ++c) rgb[i*3+c] += weight * colors[id*3+c];
        });
    }
    double residual = 0;
    for (size_t i = 0; i < rgb.size(); ++i) residual += std::pow(rgb[i] - target[i], 2);
    return residual;
}
} // namespace

int main() {
    assert(detail::budget(std::vector<float>(w*h,0.f)) == 0);
    assert(detail::budget(std::vector<float>(1408*1056,.2f)) == 64000);
    std::vector<float> target(w*h*3);
    for (int i = 0; i < w*h; ++i) for (int c = 0; c < 3; ++c)
        target[i*3+c] = (i%5 == 0 || i%w == w/2) ? .85f : .37f;
    auto rows = twoSurfaces();
    const int base = int(rows.size()/14);
    const auto original = project(rows.data(), base, camera);
    auto legacy = refine(original, target, w, h);
    auto reference = error(original, legacy, target);

    detail::add(rows, target, w, h, camera, .11f, 220);
    assert(int(rows.size()) == (base+220)*14);
    auto splats = project(rows.data(), base+220, camera);
    std::set<int> used;
    for (int id = base; id < base+220; ++id) {
        const auto& p = splats[id];
        const int x = std::lround(p.u), y = std::lround(p.v), i = y*w+x;
        assert(x >= 3 && x < w-3 && y >= 3 && y < h-3);
        assert(std::abs(x - w/2) > 1); // Mixed foreground/background boundary.
        assert(std::abs(p.z - (x < w/2 ? .997f : 4.985f)) < 1e-4f);
        for (int j : {i,i+1,i-1,i+w,i-w}) assert(!used.count(j));
        used.insert(i);
    }
    auto fitted = refine(splats, target, w, h, 1000000, FitPass::Final);
    for (float c : fitted) assert(std::isfinite(c) && c >= 0 && c <= 1);
    assert(error(splats, fitted, target) < reference);
    // Legacy selection must not depend on the point count or a prior new fit.
    assert(legacy == refine(original, target, w, h, 1000000, FitPass::Legacy));
    bool rejected = false;
    try { refine(splats, target, w, h, 10, FitPass::Final); }
    catch (const std::runtime_error&) { rejected = true; }
    assert(rejected);
    std::cout << "Reconstruction tests passed\n";
}
