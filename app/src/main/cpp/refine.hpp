#pragma once
#include <vector>
struct Projected { float u,v,a,b,c,opacity,r,g,blue,z; };
enum class FitPass { Legacy, Guide, Final };
std::vector<float> refine(const std::vector<Projected>& projected,const std::vector<float>& target,int width,int height,int maxLinks=100000000, FitPass pass=FitPass::Legacy);
std::vector<Projected> project(const float* rows,int count,const float* calibration);
