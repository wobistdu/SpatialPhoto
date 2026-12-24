#include <cstring>
// Host-only regression. Build as one translation unit, see README.
#include "replay_edge.cpp"
#include <cassert>
#include <iostream>
#include <sstream>

using namespace replay;
constexpr Camera k{1408,1056,1221.f,1221.f,703.5f,527.5f};
constexpr int n=1025; // Include a partial final block.

static std::string photo(float u, float v, int overlap = 1) {
    std::string file="ply\nformat binary_little_endian 1.0\ncomment regression\nelement vertex 1025\n";
    for (const auto field : {"x","y","z","f_dc_0","f_dc_1","f_dc_2","opacity","scale_0","scale_1","scale_2","rot_0","rot_1","rot_2","rot_3"})
        file += std::string("property float ") + field + "\n";
    file += "end_header\n";
    for (int i=0;i<n;++i) {
        const float x=(i<overlap?u:k.cx), y=(i<overlap?v:k.cy);
        Row p{(x-k.cx)/k.fx,(y-k.cy)/k.fy,1,.8f,.9f,1.f,3,
              -6.f,-6.f,-6.f,1,0,0,0};
        file.append(reinterpret_cast<const char*>(p.data()),sizeof(p));
    }
    return file;
}

static float check(float x,float y,int count=1) {
    const auto src=photo(x,y,count);
    std::istringstream in(src);
    std::ostringstream out;
    assert(feather(in,out,k)==count);
    auto result=out.str();
    assert(src.size()==result.size());
    const size_t body=src.size()-n*sizeof(Row);
    assert(src.compare(0,body,result,0,body)==0);
    for(int i=0;i<n;++i) {
        const size_t at=body+i*sizeof(Row);
        assert(src.compare(at,24,result,at,24)==0);
        assert(src.compare(at+28,28,result,at+28,28)==0);
        if(i>=count) assert(src.compare(at+24,4,result,at+24,4)==0);
    }
    float opacity;
    std::memcpy(&opacity,&result[body+24],sizeof(float));
    assert(std::isfinite(opacity) && opacity<=3.f);
    return 1.f/(1.f+std::exp(-opacity));
}

static void rejected(std::string data,Camera camera=k) {
    std::istringstream in(data);
    std::ostringstream out;
    try { feather(in,out,camera); } catch(const std::exception&) {return;}
    assert(false);
}

int main() {
    assert(check(0,k.cy)<1.e-5f);
    assert(check(k.width,k.cy)<1.e-5f);
    assert(check(k.cx,0)<1.e-5f);
    assert(check(k.cx,k.height)<1.e-5f);
    assert(check(-7,k.cy)<1.e-5f);
    assert(check(42,42)<check(42,k.cy));
    assert(check(42,k.cy,100)<check(42,k.cy));
    float last=0;
    for(int d=1;d<=84;++d) {
        const float s=check(float(d),k.cy);
        assert(s+1.e-5f>=last);
        last=s;
    }
    assert(last>.94f);
    auto f=photo(12,40);
    rejected(f+"x");
    rejected(f.substr(0,f.size()-10));
    rejected(f,{0,100,1,1,1,1});
    rejected(f,{16000,100,1,1,1,1});
    rejected(f,{500,200,-1,1,1,1});
    auto bad=f;
    bad.replace(bad.find("opacity"),7,"badtype");
    rejected(bad);
    float invalid=std::nanf("");
    std::memcpy(&f[f.size()-sizeof(Row)],&invalid,4);
    rejected(f);
    std::cout<<"Fullspace edge tests passed\n";
}
