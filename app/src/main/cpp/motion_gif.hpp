#pragma once

#include <array>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace motion {
struct Camera {
    int width, height;
    float fx, fy, cx, cy;
};

struct Pixel {
    uint8_t r, g, b;
};
using Frame = std::vector<Pixel>;
using Progress = std::function<void(int)>;

// Each direction shares the same encoded frames. Endpoints appear once per loop.
void writeLoop(const std::string& path, int width, int height, const std::vector<Frame>& views,
               const Progress& progress);
void renderGif(const std::string& scene, const Camera& camera, const std::string& path,
               const Progress& progress);
}
