// Source-view color fitting. Geometry, opacity, ordering and Gaussian count are immutable.
// Kept independent of Android so the exact production solver can be tested on desktop.
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <stdexcept>
#include <vector>
#include "splat_raster.hpp"
#include "two_workers.hpp"
namespace {
struct Link { int pixel; float weight; };
struct LinkLimit : std::runtime_error {
    LinkLimit() : std::runtime_error("Photo refinement memory budget exceeded") {}
};

std::vector<float> halfSize(const std::vector<float>& image, int w, int h) {
    std::vector<float> result((w/2)*(h/2)*3);
    for (int y = 0; y < h/2; ++y) for (int x = 0; x < w/2; ++x) {
        const int p = (2*y*w + 2*x)*3;
        for (int c = 0; c < 3; ++c) {
            result[(y*(w/2)+x)*3+c] = .25f * (image[p+c] + image[p+3+c]
                                               + image[p+3*w+c] + image[p+3*w+3+c]);
        }
    }
    return result;
}

std::vector<float> solve(const std::vector<Projected>& s, const std::vector<float>& target,
                         int w, int h, int maxLinks, FitPass pass, bool multiScale) {
    if(w<=0||h<=0||w>2048||h>2048||target.size()!=size_t(w*h*3)||s.size()>524288)throw std::runtime_error("Invalid refinement input");
    const int n=s.size();
    const auto order = frontToBack(s);
    // Fit both the capture and a smaller view. A Gaussian that is sub-pixel in
    // the window or GIF has a different filtered footprint from the full view.
    constexpr float smallWeight = 2.5f;
    const float cutoff = pass == FitPass::Final ? .0004f : 1e-6f;
    const auto small = multiScale ? halfSize(target, w, h) : std::vector<float>{};
    const int pixels = w*h + int(small.size()/3);
    std::vector<float> smallTrans(small.size()/3, 1.f);
    std::vector<float> trans(w*h,1),rgb(pixels*3),original(n*3),color(n*3),mass(n,0);
    constexpr int groupSize = 1024;
    std::vector<std::vector<Link>> groups((n + groupSize - 1) / groupSize);
    std::vector<int> offsets(n), lengths(n);
    size_t totalLinks=0;
    for(int i=0;i<n;i++) {color[i*3]=original[i*3]=s[i].r;color[i*3+1]=original[i*3+1]=s[i].g;color[i*3+2]=original[i*3+2]=s[i].blue;}
    for(auto id:order) {
        auto& packed=groups[id/groupSize];
        offsets[id]=int(packed.size());
        auto link = [&](int i, float weight, float importance) {
            if (weight <= cutoff) return;
            if (++totalLinks > size_t(maxLinks)) throw LinkLimit();
            packed.push_back({i, weight});
            mass[id] += weight * importance;
        };
        rasterize(s[id], w, h, trans, [&](int i, float weight) { link(i, weight, 1.f); });
        if (multiScale) {
            Projected p = s[id];
            p.u = .5f * (p.u - .5f);
            p.v = .5f * (p.v - .5f);
            // Scale the covariance, then reapply the .3 px² antialias filter.
            p.a = .25f * (p.a - .3f) + .3f;
            p.b *= .25f;
            p.c = .25f * (p.c - .3f) + .3f;
            rasterize(p, w/2, h/2, smallTrans,
                      [&](int i, float weight) { link(w*h+i, weight, smallWeight); });
        }
        lengths[id]=int(packed.size())-offsets[id];
    }
    // Each Gaussian appended its raster-ordered links consecutively. All groups
    // are now stable, so both traversals can share those links without copying.
    constexpr int stripHeight = 16;
    struct Range { const Link* first; int count; };
    struct Contribution { int id; Range links; };
    std::vector<Range> byId(n);
    const int stripPixels = stripHeight * w;
    const int strips = (pixels + stripPixels - 1) / stripPixels;
    std::vector<std::vector<Contribution>> byStrip(strips);
    for(int id=0;id<n;++id){
            if(!lengths[id])continue;
            Range range{groups[id/groupSize].data()+offsets[id],lengths[id]};
            byId[id] = range;
            for (int first = 0; first < range.count;) {
                const int strip = range.first[first].pixel / stripPixels;
                const int limit = (strip + 1) * stripPixels;
                int next = first + 1;
                while (next < range.count && range.first[next].pixel < limit) ++next;
                byStrip[strip].push_back({id, {range.first + first, next - first}});
                first = next;
            }
    }
    // Every pixel sees its original Gaussian-ID order. Each Gaussian then
    // accumulates its gradient in the original raster order.
    // The guide only ranks pairs. Spend more iterations on the final visible
    // colors, keeping the original bounded solve for imported scenes.
    struct Settings { int steps; float regularization, limit, momentum; };
    const Settings config = pass == FitPass::Guide ? Settings{7, .02f, .12f, .5f}
                          : pass == FitPass::Final ? Settings{15, .006f, .20f, .79f}
                          : Settings{12, .02f, .12f, 0.f};
    auto previous = color;
    for (int step = 0; step < config.steps; ++step) {
        const float beta = step + 1 == config.steps ? 0.f : config.momentum;
        twoRanges(strips, [&](int begin, int end) {
            for (int strip = begin; strip < end; ++strip) {
                const int lo = 3 * strip * stripPixels;
                const int hi = std::min(3 * (strip + 1) * stripPixels, 3 * pixels);
                std::fill(rgb.begin() + lo, rgb.begin() + hi, 0.f);
                for (const auto& run : byStrip[strip]) {
                    const float* channels = color.data() + run.id * 3;
                    for (int k = 0; k < run.links.count; ++k) {
                        const Link& link = run.links.first[k];
                        float* pixel = rgb.data() + link.pixel * 3;
                        for (int c = 0; c < 3; ++c) pixel[c] += link.weight * channels[c];
                    }
                }
                const int split = std::clamp(3*w*h, lo, hi);
                for (int i = lo; i < split; ++i) rgb[i] = target[i] - rgb[i];
                for (int i = split; i < hi; ++i)
                    rgb[i] = smallWeight * (small[i-3*w*h] - rgb[i]);
            }
        });
        twoRanges(n, [&](int begin, int end) {
            for (int id = begin; id < end; ++id) {
                if (mass[id] < .01f) continue;
                // Do not drive mostly hidden background colors to extreme values
                // just to correct a small error visible from the front.
                const float damping = config.regularization +
                    (pass == FitPass::Final ? .011f / (mass[id] + .02f) : 0.f);
                float grad[3] = {};
                const Range range = byId[id];
                for (int k = 0; k < range.count; ++k) {
                    const Link& link = range.first[k];
                    for (int c = 0; c < 3; ++c) grad[c] += link.weight * rgb[link.pixel * 3 + c];
                }
                for (int c = 0; c < 3; ++c) {
                    const int k = id * 3 + c;
                    const float delta = grad[c] / mass[id] - damping * (color[k] - original[k]);
                    const float value = std::clamp(color[k] + delta, std::max(0.f, original[k] - config.limit),
                                                   std::min(1.f, original[k] + config.limit));
                    // Momentum is only used as an intermediate estimate. Output stays in gamut.
                    color[k] = value + beta * (value - previous[k]);
                    previous[k] = value;
                }
            }
        });
    }
    return color;
}
} // namespace

std::vector<float> refine(const std::vector<Projected>& s, const std::vector<float>& target,
                          int w, int h, int maxLinks, FitPass pass) {
    if (pass == FitPass::Final && w >= 2 && h >= 2) {
        try {
            return solve(s, target, w, h, maxLinks, pass, true);
        } catch (const LinkLimit&) {
            // A dense scene must still fit within the pre-existing memory budget.
        } catch (const std::bad_alloc&) {
            // Drop the second scale and retry after releasing the link storage.
        }
    }
    return solve(s, target, w, h, maxLinks, pass, false);
}

std::vector<Projected> project(const float* rows,int n,const float* k) {
    std::vector<Projected> result(n);
    for(int i=0;i<n;i++) {
        const float* p=rows+i*14;for(int c=0;c<14;c++)if(!std::isfinite(p[c]))throw std::runtime_error("Non-finite Gaussian");
        if(p[2]<=0)throw std::runtime_error("Invalid Gaussian depth");
        double norm=0;for(int c=10;c<14;c++)norm+=double(p[c])*p[c];if(norm<1e-16)throw std::runtime_error("Invalid Gaussian rotation");norm=std::sqrt(norm);
        const double qw=p[10]/norm,qx=p[11]/norm,qy=p[12]/norm,qz=p[13]/norm;
        const double R[3][3]={{1-2*(qy*qy+qz*qz),2*(qx*qy-qw*qz),2*(qx*qz+qw*qy)}, {2*(qx*qy+qw*qz),1-2*(qx*qx+qz*qz),2*(qy*qz-qw*qx)}, {2*(qx*qz-qw*qy),2*(qy*qz+qw*qx),1-2*(qx*qx+qy*qy)}};
        const double J[2][3]={{k[0]/p[2],0,-double(k[0])*p[0]/(double(p[2])*p[2])},{0,k[1]/p[2],-double(k[1])*p[1]/(double(p[2])*p[2])}};
        double C[2][2]={};
        for(int axis=0;axis<3;axis++) {
            double a=0,b=0;for(int j=0;j<3;j++){a+=J[0][j]*R[j][axis];b+=J[1][j]*R[j][axis];}
            const double variance=std::exp(2.*p[7+axis]);C[0][0]+=a*a*variance;C[0][1]+=a*b*variance;C[1][1]+=b*b*variance;
        }
        auto&s=result[i];s={k[0]*p[0]/p[2]+k[2],k[1]*p[1]/p[2]+k[3],float(C[0][0]+.3),float(C[0][1]),float(C[1][1]+.3),float(1/(1+std::exp(-double(p[6])))),std::clamp(p[3]*.28209479177387814f+.5f,0.f,1.f),std::clamp(p[4]*.28209479177387814f+.5f,0.f,1.f),std::clamp(p[5]*.28209479177387814f+.5f,0.f,1.f),p[2]};
        if(!std::isfinite(s.u)||!std::isfinite(s.v)||!std::isfinite(s.a)||!std::isfinite(s.b)||!std::isfinite(s.c))throw std::runtime_error("Invalid projected Gaussian");
    }
    return result;
}
#ifdef __ANDROID__
#include <jni.h>
extern "C" JNIEXPORT jfloatArray JNICALL Java_com_example_spatialphoto_data_repository_PhotoColorRefinement_fit(JNIEnv* env,jobject,jfloatArray source,jintArray pixels,jint w,jint h,jfloatArray calibration) {
    try {
        const int length=env->GetArrayLength(source);
        if(length%14||length<14||length>300000*14||w<=0||h<=0||w>960||h>960||env->GetArrayLength(pixels)!=w*h||env->GetArrayLength(calibration)!=4)throw std::runtime_error("Invalid refinement arrays");
        std::vector<float> rows(length),target(w*h*3);std::vector<jint> image(w*h);float k[4];
        env->GetFloatArrayRegion(source,0,length,rows.data());env->GetFloatArrayRegion(calibration,0,4,k);env->GetIntArrayRegion(pixels,0,w*h,image.data());
        if(env->ExceptionCheck())return nullptr;
        for(int c=0;c<4;c++)if(!std::isfinite(k[c])||(c<2&&k[c]<=0))throw std::runtime_error("Invalid calibration");
        for(int i=0;i<w*h;i++){target[i*3]=((image[i]>>16)&255)/255.f;target[i*3+1]=((image[i]>>8)&255)/255.f;target[i*3+2]=(image[i]&255)/255.f;}
        auto projected=project(rows.data(),length/14,k);auto colors=refine(projected,target,w,h,40000000);
        jfloatArray result=env->NewFloatArray(colors.size());if(result)env->SetFloatArrayRegion(result,0,colors.size(),colors.data());return result;
    } catch(const std::exception&e){env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());return nullptr;}
}
#endif
