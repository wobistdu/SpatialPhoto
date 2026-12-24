#pragma once
#include <array>
#include <cmath>
#include <stdexcept>

namespace gaussian {
using Vec=std::array<double,3>;
using Matrix=std::array<Vec,3>;
inline Matrix orientation(const float* input){
    double norm=0;for(int k=0;k<4;k++)norm+=double(input[k])*input[k];
    if(norm<1e-16)throw std::runtime_error("Invalid rotation");
    norm=std::sqrt(norm);double w=input[0]/norm,x=input[1]/norm,y=input[2]/norm,z=input[3]/norm;
    return {{{1-2*(y*y+z*z),2*(x*y-w*z),2*(x*z+w*y)},
             {2*(x*y+w*z),1-2*(x*x+z*z),2*(y*z-w*x)},
             {2*(x*z-w*y),2*(y*z+w*x),1-2*(x*x+y*y)}}};
}

inline Matrix covariance(const float* row) {
    const auto r = orientation(row + 10);
    Matrix result{};
    for (int axis = 0; axis < 3; ++axis) {
        const auto variance = std::exp(2. * row[7 + axis]);
        for (int a = 0; a < 3; ++a)
            for (int b = 0; b < 3; ++b)
                result[a][b] += r[a][axis] * variance * r[b][axis];
    }
    return result;
}
} // namespace gaussian
