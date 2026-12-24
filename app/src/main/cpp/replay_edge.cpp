#include "gaussian_math.hpp"
#include <algorithm>
#include <array>
#include <cmath>
#include <fstream>
#include <stdexcept>
#include <string>
#include <vector>
#ifdef __ANDROID__
#include <jni.h>
#endif

namespace replay {
using Row = std::array<float, 14>;
static_assert(sizeof(Row) == 56);
struct Camera {
    int width, height;
    float fx, fy, cx, cy;
};

namespace {
float smooth(float x) {
    x = std::clamp(x, 0.f, 1.f);
    return x * x * (3.f - 2.f * x);
}

// Estimate overlapping splats per ray in photo space. Bilinear binning and
// lookup prevent tile boundaries from appearing in the feather.
struct Coverage {
    const float tile;
    const int cols;
    std::vector<float> mass;

    Coverage(int w, int h, float span)
        : tile(std::max(4.f, span / 6.5f)), cols(int(w / tile) + 2),
          mass(cols * (int(h / tile) + 2)) {}

    float sample(float x, float y, float add = 0.f) {
        x /= tile;
        y /= tile;
        const int i = int(x), j = int(y);
        float sum = 0;
        for (int v = j; v <= j + 1; ++v) {
            for (int u = i; u <= i + 1; ++u) {
                const float k = (1 - std::abs(x-u)) * (1 - std::abs(y-v));
                auto& value = mass[v * cols + u];
                value += k * add;
                sum += k * value;
            }
        }
        return sum;
    }
};

// Integral of a projected 2D Gaussian, in source pixels. The filter footprint
// matches the CPU reference renderer, not a head-relative mask.
float area(const Row& p, const Camera& k, float u, float v) {
    auto c = gaussian::covariance(p.data());
    const double sx = k.fx / p[2], sy = k.fy / p[2];
    const double xx = sx*sx*(c[0][0]-2*u*c[0][2]+u*u*c[2][2]) + .3;
    const double xy = sx*sy*(c[0][1]-u*c[1][2]-v*c[0][2]+u*v*c[2][2]);
    const double yy = sy*sy*(c[1][1]-2*v*c[1][2]+v*v*c[2][2]) + .3;
    const double det = xx*yy - xy*xy;
    if (!(det > 0) || !std::isfinite(det)) throw std::runtime_error("Invalid replay footprint");
    return float(6.283185307 * std::sqrt(det));
}

int copyHeader(std::istream& in, std::ostream& out) {
    std::string header;
    char ch;
    while (header.size() < 4096 && in.get(ch)) {
        header += ch;
        if (ch == '\n' && header.size() >= 11 &&
            header.compare(header.size()-11, 11, "end_header\n") == 0) break;
    }
    const std::string marker = "\nelement vertex ";
    auto at = header.find(marker);
    if (at == std::string::npos || header.find("ply\nformat binary_little_endian 1.0\n") != 0)
        throw std::runtime_error("Invalid replay PLY");
    const int n = std::stoi(header.substr(at + marker.size()));
    std::string expected = marker + std::to_string(n) + "\n";
    for (auto field : {"x","y","z","f_dc_0","f_dc_1","f_dc_2","opacity",
                       "scale_0","scale_1","scale_2","rot_0","rot_1","rot_2","rot_3"})
        expected += std::string("property float ") + field + "\n";
    if (n < 101 || n > 330000 || header.substr(at) != expected + "end_header\n")
        throw std::runtime_error("Unsupported replay PLY");
    out << header;
    return n;
}
} // namespace

// Only the temporary Full Space copy changes. Preserve order, count, colors,
// geometry and the interior byte-for-byte; never decode a second full cloud.
int feather(std::istream& in, std::ostream& out, const Camera& k) {
    if (k.width <= 0 || k.height <= 0 || k.width > 8192 || k.height > 8192 ||
        !(k.fx > 0 && k.fy > 0) || !std::isfinite(k.fx + k.fy + k.cx + k.cy))
        throw std::runtime_error("Invalid replay intrinsics");
    const int count = copyHeader(in, out);
    const auto start = in.tellg();
    const float span = .08f * std::min(k.width, k.height);
    Coverage coverage(k.width, k.height, span);
    std::vector<Row> rows(1024);
    int changed = 0;
    for (int pass = 0; pass < 2; ++pass) {
        in.seekg(start);
        for (int base = 0; base < count; base += int(rows.size())) {
            const int n = std::min(count-base, int(rows.size()));
            if (!in.read(reinterpret_cast<char*>(rows.data()), n*sizeof(Row)))
                throw std::runtime_error("Short replay PLY");
            for (int i = 0; i < n; ++i) {
                Row& p = rows[i];
                const float z = p[2];
                if (!(z > 0) || !std::isfinite(z) || !std::isfinite(p[6]))
                    throw std::runtime_error("Invalid replay point");
                const float u = p[0]/z, v = p[1]/z;
                const float x = k.fx*u+k.cx, y = k.fy*v+k.cy;
                if (!std::isfinite(x) || !std::isfinite(y))
                    throw std::runtime_error("Invalid replay projection");
                const float dx = std::min(x, k.width-x), dy = std::min(y, k.height-y);
                const float edge = std::min(dx,dy);
                if (edge >= span + (pass == 0 ? 2*coverage.tile : 0.f)) continue;
                const float alpha = 1.f/(1.f + std::exp(-p[6]));
                if (pass == 0) {
                    if (edge >= 0)
                        coverage.sample(x,y,alpha*area(p,k,u,v)/(coverage.tile*coverage.tile));
                    continue;
                }
                const float mask = smooth(dx/span) * smooth(dy/span);
                float gain = 0;
                if (mask > 0) {
                    // Invert A ≈ 1-exp(-density*gain). Multiplying individual
                    // opacities by the mask alone leaves dense regions opaque.
                    const float d = std::clamp(coverage.sample(x,y), .5f, 42.f);
                    gain = -std::log((1.f-mask) + mask*std::exp(-d)) / d;
                    // Ease back to the original opacity before the intact interior.
                    const float t = smooth((edge/span - .78f)/.22f);
                    gain += (1.f-gain)*t*t*t;
                }
                const float a = std::clamp(alpha*gain, 1.e-7f, .9999999f);
                p[6] = std::min(p[6], std::log(a/(1.f-a)));
                ++changed;
            }
            if (pass && !out.write(reinterpret_cast<const char*>(rows.data()),n*sizeof(Row)))
                throw std::runtime_error("Replay cache write failed");
        }
        if (pass==1 && in.peek()!=EOF) throw std::runtime_error("Unexpected replay data");
    }
    if (!out.flush() || !changed) throw std::runtime_error("Replay cache incomplete");
    return changed;
}
} // namespace replay

#ifdef __ANDROID__
extern "C" JNIEXPORT jint JNICALL
Java_com_example_spatialphoto_replay_ReplayEdge_prepareFile(
    JNIEnv* env, jobject, jstring source, jstring dest, jint width, jint height,
    jfloat fx, jfloat fy, jfloat cx, jfloat cy) {
    auto path = [&](jstring text) {
        const char* s = env->GetStringUTFChars(text, nullptr);
        if (!s) throw std::bad_alloc();
        std::string p(s);
        env->ReleaseStringUTFChars(text,s);
        return p;
    };
    try {
        std::ifstream in(path(source),std::ios::binary);
        std::ofstream out(path(dest),std::ios::binary);
        const auto n = replay::feather(in,out,{width,height,fx,fy,cx,cy});
        out.close();
        if (!out) throw std::runtime_error("Incomplete replay file");
        return n;
    } catch(const std::exception& e) {
        if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/io/IOException"),e.what());
        return 0;
    }
}
#endif
