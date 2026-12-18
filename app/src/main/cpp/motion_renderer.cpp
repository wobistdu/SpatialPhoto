#include "motion_gif.hpp"
#include "gaussian_math.hpp"
#include "two_workers.hpp"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <stdexcept>
#ifdef __ANDROID__
#include <jni.h>
#endif

namespace motion {
namespace {
constexpr int longestSide = 640;
constexpr int steps = 24;
constexpr float pi = 3.14159265f;

struct Gaussian {
    float x, y, z, opacity, r, g, b;
    float xx, xy, xz, yy, yz, zz;
};

std::vector<Gaussian> loadScene(const std::string& path) {
    std::ifstream in(path, std::ios::binary);
    std::string header;
    for (int i = 0; i < 4096; ++i) {
        char c;
        if (!in.get(c)) break;
        header += c;
        if (c == '\n' && header.size() >= 11 && header.compare(header.size() - 11, 11, "end_header\n") == 0)
            break;
    }
    const std::string marker = "\nelement vertex ";
    const size_t at = header.find(marker);
    if (at == std::string::npos || header.find("ply\nformat binary_little_endian 1.0\n") != 0)
        throw std::runtime_error("Invalid camera PLY");
    const int count = std::stoi(header.substr(at + marker.size()));
    std::string schema = marker + std::to_string(count) + "\n";
    for (auto field : {"x","y","z","f_dc_0","f_dc_1","f_dc_2","opacity","scale_0","scale_1","scale_2","rot_0","rot_1","rot_2","rot_3"})
        schema += std::string("property float ") + field + "\n";
    if (count <= 100 || count > 330000 || header.substr(at) != schema + "end_header\n")
        throw std::runtime_error("Unsupported camera PLY");
    std::vector<Gaussian> points;
    points.reserve(count);
    auto color = [](float v) { return std::clamp(.5f + .28209479f * v, 0.f, 1.f); };
    for (int i = 0; i < count; ++i) {
        float row[14];
        if (!in.read(reinterpret_cast<char*>(row), sizeof(row))) throw std::runtime_error("Short PLY");
        for (float v : row) if (!std::isfinite(v)) throw std::runtime_error("Nonfinite Gaussian");
        if (row[2] <= 0) throw std::runtime_error("Invalid camera depth");
        const float alpha = 1.f / (1.f + std::exp(-row[6]));
        if (alpha < 1.f / 255) continue;
        const auto c = gaussian::covariance(row);
        points.push_back({row[0],row[1],row[2],alpha,color(row[3]),color(row[4]),color(row[5]),
            float(c[0][0]),float(c[0][1]),float(c[0][2]),float(c[1][1]),float(c[1][2]),float(c[2][2])});
    }
    if (in.peek() != EOF || points.empty()) throw std::runtime_error("Invalid scene size");
    // Keep the same depth order for the short orbit, including ties between
    // overlapping points on one surface. Re-sorting ties causes shimmer.
    std::stable_sort(points.begin(), points.end(), [](const Gaussian& a, const Gaussian& b) {
        return a.z < b.z;
    });
    return points;
}

struct Orbit {
    float focus, angle, zoom;
};

Orbit chooseOrbit(const std::vector<Gaussian>& points, const Camera& cam) {
    // Use inverse-depth percentiles so a distant sky cannot dominate the pivot.
    std::vector<float> z;
    for (const auto& p : points) if (p.opacity >= .2f) z.push_back(p.z);
    if (z.empty()) throw std::runtime_error("No visible surface");
    const float nearDepth = z[z.size() / 100], farDepth = z[z.size() * 99 / 100];
    const float focus = 2.f / (1.f / nearDepth + 1.f / farDepth);
    const float spread = focus / nearDepth - 1.f;
    const float angle = std::min(.075f, .031f * cam.width / (cam.fx * std::max(spread, .1f)));
    // Reserve a common frame for the entire orbit. Compute the most restrictive
    // visible edge at the two extremes, allowing for perspective and lens offset.
    float zoom = 1.035f;
    for (float a : {-angle, angle}) {
        const float c = std::cos(a), s = std::sin(a);
        for (float depth : {nearDepth, farDepth}) {
            for (float u : {-.5f, cam.width - .5f}) {
                const float x = (u - cam.cx) * depth / cam.fx;
                const float cameraZ = focus + c * (depth - focus) - s * x;
                const float cameraX = c * x + s * (depth - focus);
                const float screenX = cam.fx * cameraX / cameraZ + cam.cx;
                const float margin = std::abs(screenX + .5f - cam.width * .5f);
                zoom = std::max({zoom, cam.width * .5f / std::max(1.f, margin), cameraZ / depth});
            }
        }
    }
    return {focus, angle, std::min(zoom * 1.02f, 1.22f)};
}

struct Sample { float r = 0, g = 0, b = 0, trans = 1; };

Frame render(const std::vector<Gaussian>& points, const Camera& cam, float focus, float angle) {
    const int w = cam.width, h = cam.height;
    const float c = std::cos(angle), s = std::sin(angle);
    std::vector<Sample> image(w * h);
    for (const auto& point : points) {
        const float z = focus + c * (point.z - focus) - s * point.x;
        if (z < .001f) continue;
        const float u = (c * point.x + s * (point.z - focus)) / z, v = point.y / z;
        const float px = cam.fx * u + cam.cx, py = cam.fy * v + cam.cy;
        // Project the full 3D covariance through the rotated pinhole camera.
        const float dx = cam.fx / z, dy = cam.fy / z;
        const float ax = c + s * u, az = s - c * u, bx = s * v, bz = -c * v;
        const float tx = ax * point.xx + az * point.xz;
        const float tz = ax * point.xz + az * point.zz;
        const float a = dx * dx * (ax * tx + az * tz) + .30f;
        const float b = dx * dy * (bx * tx + bz * tz + ax * point.xy + az * point.yz);
        const float d = dy * dy * (point.yy + bx * (2 * point.xy + bx * point.xx) +
            bz * (2 * point.yz + bz * point.zz + 2 * bx * point.xz)) + .30f;
        const float det = a * d - b * b;
        if (!(det > 0) || !std::isfinite(det) || !(a > 0 && d > 0)) continue;
        const float rx = 3 * std::sqrt(a), ry = 3 * std::sqrt(d);
        if (px + rx < 0 || py + ry < 0 || px - rx >= w || py - ry >= h) continue;
        const int x0 = int(std::max(0.f, std::ceil(px - rx)));
        const int x1 = int(std::min(float(w - 1), std::floor(px + rx)));
        const int y0 = int(std::max(0.f, std::ceil(py - ry)));
        const int y1 = int(std::min(float(h - 1), std::floor(py + ry)));
        const float ia = d / det, ib = -2 * b / det, ic = a / det;
        for (int y = y0; y <= y1; ++y) {
            const float ey = y - py;
            for (int x = x0; x <= x1; ++x) {
                auto& pixel = image[y * w + x];
                if (pixel.trans < .001f) continue;
                const float ex = x - px;
                const float q = ex * (ia * ex + ib * ey) + ic * ey * ey;
                if (q > 9) continue;
                const float alpha = std::min(.99f, point.opacity * std::exp(-.5f * q));
                if (alpha < 1.f / 255) continue;
                const float weight = pixel.trans * alpha;
                pixel.r += point.r * weight;
                pixel.g += point.g * weight;
                pixel.b += point.b * weight;
                pixel.trans *= 1 - alpha;
            }
        }
    }
    // A GIF has no partial alpha. Extend the nearest covered samples across
    // small disocclusions instead of compositing incomplete edges against black.
    Frame frame(w * h);
    auto channel = [](float v) { return uint8_t(std::clamp(v * 255 + .5f, 0.f, 255.f)); };
    int covered = 0;
    for (int y = 0; y < h; ++y) {
        int previous = -1;
        for (int x = 0; x < w; ++x) {
            const int index = y * w + x;
            const auto& p = image[index];
            if (p.trans > .75f) continue;
            const float scale = 1.f / (1.f - p.trans);
            frame[index] = {channel(p.r * scale), channel(p.g * scale), channel(p.b * scale)};
            for (int fill = previous + 1; fill < x; ++fill)
                frame[y * w + fill] = frame[y * w + (previous >= 0 && fill - previous < x - fill ? previous : x)];
            previous = x;
            ++covered;
        }
        if (previous >= 0)
            std::fill(frame.begin() + y * w + previous + 1, frame.begin() + (y + 1) * w, frame[y * w + previous]);
    }
    if (covered < w * h / 2) throw std::runtime_error("Not enough visible pixels");
    return frame;
}
} // namespace

void renderGif(const std::string& scene, const Camera& camera, const std::string& path, const Progress& progress) {
    if (camera.width <= 0 || camera.height <= 0 || camera.width > 16384 || camera.height > 16384 ||
        !(camera.fx > 0 && camera.fy > 0 && camera.cx >= 0 && camera.cy >= 0 &&
          camera.cx <= camera.width && camera.cy <= camera.height &&
          std::isfinite(camera.fx) && std::isfinite(camera.fy)))
        throw std::runtime_error("Invalid lens calibration");
    const auto points = loadScene(scene);
    const Orbit orbit = chooseOrbit(points, camera);
    const float scale = float(longestSide) / std::max(camera.width, camera.height);
    const int w = int(std::round(camera.width * scale)), h = int(std::round(camera.height * scale));
    if (w < 16 || h < 16) throw std::runtime_error("Invalid aspect ratio");
    const float zoom = scale * orbit.zoom;
    const Camera view{w, h, camera.fx * zoom, camera.fy * zoom,
        (camera.cx + .5f - camera.width * .5f) * zoom + (w - 1) * .5f,
        (camera.cy + .5f - camera.height * .5f) * zoom + (h - 1) * .5f};
    progress(5);
    std::vector<Frame> views(steps + 1);
    for (int first = 0; first <= steps; first += 2) {
        const int count = std::min(2, steps + 1 - first);
        twoRanges(count, [&](int begin, int end) {
            for (int i = first + begin; i < first + end; ++i) {
                const float angle = -orbit.angle * std::cos(pi * i / steps);
                views[i] = render(points, view, orbit.focus, angle);
            }
        });
        progress(5 + (first + count) * 70 / (steps + 1));
    }
    writeLoop(path, w, h, views, progress);
}
} // namespace motion

#ifdef __ANDROID__
extern "C" JNIEXPORT void JNICALL
Java_com_example_spatialphoto_data_repository_MotionPhotoRenderer_render(
        JNIEnv* env, jobject, jstring source, jstring output, jint w, jint h,
        jfloat fx, jfloat fy, jfloat cx, jfloat cy, jobject progress) {
    try {
        auto path = [&](jstring text) {
            const char* chars = env->GetStringUTFChars(text, nullptr);
            if (!chars) throw std::bad_alloc();
            std::string value(chars);
            env->ReleaseStringUTFChars(text, chars);
            return value;
        };
        auto accept = env->GetMethodID(env->GetObjectClass(progress), "accept", "(I)V");
        if (!accept) return;
        motion::renderGif(path(source), {w,h,fx,fy,cx,cy}, path(output), [&](int value) {
            env->CallVoidMethod(progress, accept, value);
            if (env->ExceptionCheck()) throw std::runtime_error("Cancelled");
        });
    } catch (const std::exception& e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
    }
}
#endif
