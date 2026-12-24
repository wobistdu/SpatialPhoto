#pragma once
#include <vector>

namespace detail {
// Keep the overall limit fixed. Reserve fewer points for low-texture photos.
int budget(const std::vector<float>& edgeStrength);

// Append at most 'amount' detail points in the same camera coordinates as rows.
void add(std::vector<float>& rows, const std::vector<float>& rgb, int w, int h,
         const float* calibration, float lateralOffset, int amount);
} // namespace detail
