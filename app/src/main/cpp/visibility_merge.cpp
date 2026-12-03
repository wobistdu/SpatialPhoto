#include "refine.hpp"
#include "two_workers.hpp"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <functional>
#include <limits>
#include <numeric>
#include <queue>
#include <stdexcept>
#include <string>
#ifdef __ANDROID__
#include <android/log.h>
#include <jni.h>
#define MERGE_LOG(...) __android_log_print(ANDROID_LOG_INFO,"SpatialPhotoMerge",__VA_ARGS__)
#else
#define MERGE_LOG(...) std::fprintf(stderr,__VA_ARGS__)
#endif

namespace {
constexpr int nativeCount=524288, targetCount=330000;
constexpr double sh=.28209479177387814;
// Reference experiments used stereo-derived offsets of .098 and .121 SHARP units.
// The capture path supplies one image, so sample the midpoint on both sides.
constexpr double lateralOffset=.11;
using Vec=std::array<double,3>;
using Matrix=std::array<Vec,3>;
using Row=std::array<float,14>;
struct Splat {Vec pos,raw,guide;Matrix cov;double opacity;bool protect=false;};
struct Footprint {double u,v,xx,xy,yy;double area()const{return std::sqrt(std::max(1e-15,xx*yy-xy*xy));}};
Matrix orientation(const float* input){
    double norm=0;for(int k=0;k<4;k++)norm+=double(input[k])*input[k];
    if(norm<1e-16)throw std::runtime_error("Invalid rotation");
    norm=std::sqrt(norm);double w=input[0]/norm,x=input[1]/norm,y=input[2]/norm,z=input[3]/norm;
    return {{{1-2*(y*y+z*z),2*(x*y-w*z),2*(x*z+w*y)},
             {2*(x*y+w*z),1-2*(x*x+z*z),2*(y*z-w*x)},
             {2*(x*z-w*y),2*(y*z+w*x),1-2*(x*x+y*y)}}};
}
Footprint footprint(const Splat& s,const float* k,double offset){
    const auto& c=s.cov;double z=s.pos[2],u=(s.pos[0]-offset)/z,v=s.pos[1]/z,fx=k[0]/z,fy=k[1]/z;
    return {k[0]*u+k[2],k[1]*v+k[3],(c[0][0]-2*u*c[0][2]+u*u*c[2][2])*fx*fx+.3,
        (c[0][1]-u*c[1][2]-v*c[0][2]+u*v*c[2][2])*fx*fy,
        (c[1][1]-2*v*c[1][2]+v*v*c[2][2])*fy*fy+.3};
}
std::vector<float> readSource(const std::string& path){
    std::ifstream f(path,std::ios::binary);std::string l;bool count=false;
    while(std::getline(f,l)&&l!="end_header"){if(l=="element vertex 524288")count=true;if(f.tellg()>4096)break;}
    if(!count||l!="end_header")throw std::runtime_error("Expected SHARP 1024 PLY");
    std::vector<float> rows(nativeCount*14);
    if(!f.read(reinterpret_cast<char*>(rows.data()),rows.size()*sizeof(float)))throw std::runtime_error("Incomplete SHARP output");
    return rows;
}
std::vector<Splat> decode(const std::vector<float>& rows,const std::vector<float>& guide){
    std::vector<Splat> out(nativeCount);
    for(int i=0;i<nativeCount;i++){
        auto p=rows.data()+i*14;auto& s=out[i];auto r=orientation(p+10);
        for(int j=0;j<3;j++){s.pos[j]=p[j];s.raw[j]=std::clamp(.5+sh*p[3+j],0.,1.);s.guide[j]=guide[i*3+j];}
        s.opacity=1./(1+std::exp(-double(p[6])));
        for(int j=0;j<3;j++){auto variance=std::exp(2.*p[7+j]);for(int a=0;a<3;a++)for(int b=0;b<3;b++)s.cov[a][b]+=r[a][j]*variance*r[b][j];}
    }
    return out;
}
struct Visible {float mass{},peak{};};
std::vector<Visible> sample(const std::vector<Splat>& splats,const std::vector<int>& sorted,const float* k,int w,int h,double dx){
    std::vector<float> transmit(w*h,1.f);std::vector<Visible> weights(splats.size());
    for(int id:sorted){
        auto f=footprint(splats[id],k,dx);
        float u=f.u,v=f.v,xx=f.xx,xy=f.xy,yy=f.yy,det=xx*yy-xy*xy;
        if(!(det>0))continue;
        float ax=yy/det,ay=xx/det,axy=-2*xy/det,rx=3*std::sqrt(xx),ry=3*std::sqrt(yy);
        auto lo=[](float x,int n){return int(std::clamp(std::floor(x),0.f,float(n)));};
        auto hi=[](float x,int n){return int(std::clamp(std::ceil(x),-1.f,float(n-1)));};
        int x0=lo(u-rx,w),x1=hi(u+rx,w),y0=lo(v-ry,h),y1=hi(v+ry,h);
        for(int y=y0;y<=y1;y++)for(int x=x0;x<=x1;x++){
            auto &t=transmit[y*w+x];if(t<.0001f)continue;
            float ex=x-u,ey=y-v,q=ax*ex*ex+axy*ex*ey+ay*ey*ey;if(q>9)continue;
            float alpha=std::min(.99f,float(splats[id].opacity)*std::exp(-.5f*q));if(alpha<1.f/255)continue;
            float weight=t*alpha;t*=1-alpha;weights[id].mass+=weight;weights[id].peak=std::max(weights[id].peak,weight);
        }
    }
    return weights;
}
int protectBackground(std::vector<Splat>& splats,const float* k,int w,int h,double offset){
    std::vector<int> order(splats.size());std::iota(order.begin(),order.end(),0);
    std::stable_sort(order.begin(),order.end(),[&](int a,int b){return splats[a].pos[2]<splats[b].pos[2];});
    std::vector<Visible> front, side;
    twoRanges(2,[&](int begin,int end){
        for(int view=begin;view<end;++view){
            if(view==0)front=sample(splats,order,k,w,h,0);
            else side=sample(splats,order,k,w,h,-offset);
        }
    });
    auto mergeView=[&](const std::vector<Visible>& view){
        for(size_t i=0;i<side.size();i++){
            side[i].peak=std::max(side[i].peak,view[i].peak);
            side[i].mass=std::max(side[i].mass,view[i].mass);
        }
    };
    std::vector<Visible> halfViews[2];
    twoRanges(2,[&](int begin,int end){
        for(int view=begin;view<end;++view)halfViews[view]=sample(splats,order,k,w,h,(view==0?-.5:.5)*offset);
    });
    for(auto& view:halfViews){mergeView(view);std::vector<Visible>().swap(view);}
    mergeView(sample(splats,order,k,w,h,offset));
    int protectedCount=0;
    for(size_t i=0;i<side.size();i++){
        auto f=front[i],s=side[i];splats[i].protect=(f.peak<.015f&&s.peak>.025f)||(s.mass>3*f.mass+.05f&&s.peak>f.peak+.09f);
        protectedCount+=splats[i].protect;
    }
    return protectedCount;
}
std::vector<float> imageEdges(const std::vector<float>& rgb,int w,int h){
    std::vector<float> lum(w*h),mag(w*h),edge(w*h);
    for(int i=0;i<w*h;i++)lum[i]=.21*rgb[3*i]+.72*rgb[3*i+1]+.07*rgb[3*i+2];
    auto idx=[&](int x,int y){return std::clamp(y,0,h-1)*w+std::clamp(x,0,w-1);};
    for(int y=0;y<h;y++)for(int x=0;x<w;x++){
        double gx=0,gy=0;for(int d=-1;d<=1;d++){int weight=(d==0?2:1);
            gx+=weight*(lum[idx(x+1,y+d)]-lum[idx(x-1,y+d)]);
            gy+=weight*(lum[idx(x+d,y+1)]-lum[idx(x+d,y-1)]);}
        mag[y*w+x]=std::hypot(gx,gy)/4;
    }
    for(int y=0;y<h;y++)for(int x=0;x<w;x++)
        for(int dy=-1;dy<=1;dy++)for(int dx=-1;dx<=1;dx++)edge[y*w+x]=std::max(edge[y*w+x],mag[idx(x+dx,y+dy)]);
    return edge;
}
// Exact nearest neighbours in (u, v, 125 log(z)). Median splits fit in an index array.
class Neighbours {
    using Match=std::pair<double,int>;
    const std::vector<Vec>& points;
    std::vector<int> ids;
    std::vector<unsigned char> axes;
    void build(int low,int high){
        if(low>=high)return;
        int mid=(low+high)/2;Vec lower=points[ids[low]],upper=lower;
        for(int i=low+1;i<high;i++)for(int j=0;j<3;j++){lower[j]=std::min(lower[j],points[ids[i]][j]);upper[j]=std::max(upper[j],points[ids[i]][j]);}
        int axis=0;for(int j=1;j<3;j++)if(upper[j]-lower[j]>upper[axis]-lower[axis])axis=j;
        axes[mid]=axis;std::nth_element(ids.begin()+low,ids.begin()+mid,ids.begin()+high,[&](int a,int b){return points[a][axis]<points[b][axis]||(points[a][axis]==points[b][axis]&&a<b);});
        build(low,mid);build(mid+1,high);
    }
    void search(int start,int end,int id,std::array<Match,9>& best,int& size)const{
        if(start>=end)return;int m=(start+end)/2,j=ids[m],axis=axes[m];double d=points[id][axis]-points[j][axis];
        if(j!=id){double distance=0;for(int k=0;k<3;k++){double v=points[id][k]-points[j][k];distance+=v*v;}
            Match candidate{distance,j};
            if(size<9){best[size++]=candidate;std::push_heap(best.begin(),best.begin()+size);}
            else if(candidate<best[0]){std::pop_heap(best.begin(),best.end());best.back()=candidate;std::push_heap(best.begin(),best.end());}}
        if(d<0){search(start,m,id,best,size);if(size<9||d*d<=best[0].first)search(m+1,end,id,best,size);}
        else{search(m+1,end,id,best,size);if(size<9||d*d<=best[0].first)search(start,m,id,best,size);}
    }
public:
    Neighbours(const std::vector<Vec>& p,const std::vector<Splat>& s):points(p){
        for(int i=0;i<int(p.size());i++)if(!s[i].protect)ids.push_back(i);
        axes.resize(ids.size());build(0,ids.size());
    }
    const std::vector<int>& traversalOrder() const {return ids;}
    int query(int i,std::array<Match,9>& best)const{int n=0;search(0,ids.size(),i,best,n);return n;}
};
struct Candidate {float cost;int i,j;};
double distanceCost(const Footprint& a,const Footprint& b,double da,double db){
    double xx=(a.xx+b.xx)*.5,xy=(a.xy+b.xy)*.5,yy=(a.yy+b.yy)*.5,det=std::max(1e-12,xx*yy-xy*xy);
    double x=a.u-b.u,y=a.v-b.v,q=(yy*x*x-2*xy*x*y+xx*y*y)/det;
    return std::max(0.,.125*q+.5*std::log(det/(da*db)));
}
void combine(Splat& a,const Splat& b,const Footprint& fa,const Footprint& fb,double areaA,double areaB,const float* k){
    double ma=a.opacity*areaA,mb=b.opacity*areaB,t=mb/(ma+mb);Vec delta;
    for(int l=0;l<3;l++){delta[l]=b.pos[l]-a.pos[l];a.pos[l]+=t*delta[l];a.raw[l]+=t*(b.raw[l]-a.raw[l]);a.guide[l]+=t*(b.guide[l]-a.guide[l]);}
    for(int l=0;l<3;l++)for(int m=0;m<3;m++)a.cov[l][m]+=t*(b.cov[l][m]-a.cov[l][m])+t*(1-t)*delta[l]*delta[m];
    double xx=fa.xx+fb.xx,xy=fa.xy+fb.xy,yy=fa.yy+fb.yy,det=xx*yy-xy*xy,x=fa.u-fb.u,y=fa.v-fb.v;
    double joint=a.opacity*b.opacity*areaA*areaB/std::sqrt(det)*std::exp(-.5*(yy*x*x-2*xy*x*y+xx*y*y)/det);
    double mass=ma+mb-joint,factor=std::clamp(mass/(footprint(a,k,0).area()*.995),1.,1.65);
    for(auto& row:a.cov)for(double& element:row)element*=factor;
    a.opacity=std::clamp(mass/footprint(a,k,0).area(),1e-6,.999999);
}
// Match the float projection of the serialized PLY used by WindowPhotoGeometry.
bool insidePhoto(const Splat& s,const float* k,int w,int h){
    float z=static_cast<float>(s.pos[2]);
    float u=(k[0]*static_cast<float>(s.pos[0])/z+k[2])/w;
    float v=(k[1]*static_cast<float>(s.pos[1])/z+k[3])/h;
    return z>0 && u>0 && u<1 && v>0 && v<1;
}
void reduce(std::vector<Splat>& s,const float* cam,const std::vector<float>& edges,int w,int h,double offset,int& inFrame){
    int n=s.size();std::vector<Footprint> v(n);std::vector<Vec> points(n);std::vector<double> area(n),edge(n);
    for(int i=0;i<n;i++){v[i]=footprint(s[i],cam,0);points[i]={v[i].u,v[i].v,125*std::log(s[i].pos[2])};area[i]=v[i].area();
        int u=int(std::nearbyint(std::clamp(v[i].u,0.,double(w-1)))),y=int(std::nearbyint(std::clamp(v[i].v,0.,double(h-1))));edge[i]=edges[y*w+u];}
    Neighbours tree(points,s);
    const auto& eligible=tree.traversalOrder();
    const int perPoint = std::clamp(int(eligible.size()) - 1, 0, 9);
    std::vector<Candidate> candidates(eligible.size() * perPoint);
    twoRanges(int(eligible.size()), [&](int begin, int end) {
      for (int index=begin;index<end;++index) {
        const int i=eligible[index];
        std::array<std::pair<double,int>,9> near;int nFound=tree.query(i,near);
        for(int l=0;l<nFound;l++){
            int j=near[l].second;double col=0;for(int a=0;a<3;a++){double d=s[i].guide[a]-s[j].guide[a];col+=d*d;}
            double cost=1.5*distanceCost(v[i],v[j],area[i],area[j])+8*std::sqrt(col/3)+.2*std::abs(points[i][2]-points[j][2])+
                .45*cam[0]*offset*std::abs(1/s[i].pos[2]-1/s[j].pos[2])+.45*(edge[i]+edge[j])*std::min(3.,std::hypot(v[i].u-v[j].u,v[i].v-v[j].v));
            candidates[size_t(index)*perPoint+l]={float(cost),i,j};
        }
      }
    });
    auto cheaper=[](const Candidate& a,const Candidate& b){
        if(a.cost!=b.cost)return a.cost<b.cost;
        if(a.i!=b.i)return a.i<b.i;
        return a.j<b.j;
    };
    // The greedy pass typically stops in the cheapest quarter. Sort the
    // remaining pairs only if needed, with the same total ordering throughout.
    auto split=candidates.begin()+candidates.size()/4;
    std::nth_element(candidates.begin(),split,candidates.end(),cheaper);
    std::sort(candidates.begin(),split,cheaper);
    int merged=0,limit=int(std::nearbyint(.22*n));
    std::vector<bool> used(n),drop(n);
    for(auto it=candidates.begin();it!=candidates.end();++it){
        if(it==split)std::sort(it,candidates.end(),cheaper);
        const Candidate& p=*it;
        if(used[p.i]||used[p.j])continue;
        inFrame-=int(insidePhoto(s[p.i],cam,w,h))+int(insidePhoto(s[p.j],cam,w,h));
        used[p.i]=used[p.j]=true;drop[p.j]=true;combine(s[p.i],s[p.j],v[p.i],v[p.j],area[p.i],area[p.j],cam);
        inFrame+=int(insidePhoto(s[p.i],cam,w,h));
        ++merged;
        if(inFrame<=targetCount || merged==limit)break;
    }
    if(!merged){
        // Only protected points remain eligible for reducing the visible budget.
        for(auto& splat:s)splat.protect=false;
        return;
    }
    int out=0;for(int i=0;i<n;i++)if(!drop[i]){if(i!=out)s[out]=s[i];out++;}s.resize(out);
}
// Jacobi rotations diagonalize a symmetric covariance and preserve a right-handed frame.
Row encode(const Splat& s){
    Matrix a=s.cov,v={{{1,0,0},{0,1,0},{0,0,1}}};
    for(int iter=0;iter<24;iter++){
        int p=0,q=1;
        for(int i=0;i<3;i++)for(int j=i+1;j<3;j++)if(std::abs(a[i][j])>std::abs(a[p][q])){p=i;q=j;}
        if(std::abs(a[p][q])<1e-18)break;
        double t=.5*std::atan2(2*a[p][q],a[q][q]-a[p][p]),cs=std::cos(t),sn=std::sin(t);
        double pp=a[p][p],qq=a[q][q],pq=a[p][q];
        a[p][p]=cs*cs*pp-2*cs*sn*pq+sn*sn*qq;a[q][q]=sn*sn*pp+2*cs*sn*pq+cs*cs*qq;a[p][q]=a[q][p]=0;
        for(int k=0;k<3;k++){
            if(k!=p&&k!=q){double kp=a[k][p],kq=a[k][q];a[p][k]=a[k][p]=cs*kp-sn*kq;a[q][k]=a[k][q]=sn*kp+cs*kq;}
            double kp=v[k][p],kq=v[k][q];v[k][p]=cs*kp-sn*kq;v[k][q]=sn*kp+cs*kq;
        }
    }
    std::array<double,4> quat;double trace=v[0][0]+v[1][1]+v[2][2];
    if(trace>0){double t=2*std::sqrt(trace+1);quat={t/4,(v[2][1]-v[1][2])/t,(v[0][2]-v[2][0])/t,(v[1][0]-v[0][1])/t};}
    else {
        int i=0;if(v[1][1]>v[i][i])i=1;if(v[2][2]>v[i][i])i=2;int j=(i+1)%3,k=(i+2)%3;double t=2*std::sqrt(1+v[i][i]-v[j][j]-v[k][k]);
        quat[0]=(v[k][j]-v[j][k])/t;quat[1+i]=t/4;quat[1+j]=(v[i][j]+v[j][i])/t;quat[1+k]=(v[i][k]+v[k][i])/t;
    }
    Row r{};for(int j=0;j<3;j++){r[j]=s.pos[j];r[3+j]=(s.raw[j]-.5)/sh;r[7+j]=.5*std::log(std::max(1e-16,a[j][j]));}
    r[6]=std::log(s.opacity/(1-s.opacity));for(int j=0;j<4;j++)r[10+j]=quat[j];return r;
}
void writeOutput(const std::string& path,std::vector<float>& rows,const std::vector<float>& colors){
    const size_t count=rows.size()/14;
    std::ofstream f(path,std::ios::binary);
    f<<"ply\nformat binary_little_endian 1.0\ncomment SpatialPhoto_SHARP1024_visibility_merge_framed_v2\nelement vertex "<<count<<"\n";
    for(auto field:{"x","y","z","f_dc_0","f_dc_1","f_dc_2","opacity","scale_0","scale_1","scale_2","rot_0","rot_1","rot_2","rot_3"})f<<"property float "<<field<<"\n";
    f<<"end_header\n";
    for(size_t i=0;i<count;i++)for(int j=0;j<3;j++)rows[i*14+3+j]=(colors[3*i+j]-.5f)/float(sh);
    auto writeStart=std::chrono::steady_clock::now();
    f.write(reinterpret_cast<const char*>(rows.data()),rows.size()*sizeof(float));f.close();if(!f)throw std::runtime_error("Cannot save merged PLY");
    MERGE_LOG("PLY_WRITE ms=%.1f",std::chrono::duration<double,std::milli>(std::chrono::steady_clock::now()-writeStart).count());
}
int runMerge(const std::string& input,const std::string& output,const std::vector<float>& rgb,int w,int h,const float* k,const std::function<void(int)>& stage){
    using Clock=std::chrono::steady_clock;auto start=Clock::now();
    auto mark=start;
    auto lap=[&](const char* label){auto now=Clock::now();MERGE_LOG("POST_STEP %s %.1f",label,std::chrono::duration<double,std::milli>(now-mark).count());mark=now;};
    stage(0);
    std::vector<Splat> s;
    {
        auto rows=readSource(input);lap("read");
        auto guide=refine(project(rows.data(),nativeCount,k),rgb,w,h);
        lap("guide_fit");s=decode(rows,guide);
    }
    lap("decode");stage(1);auto fitted=Clock::now();int pinned=protectBackground(s,k,w,h,lateralOffset);lap("visibility");auto edges=imageEdges(rgb,w,h);
    auto inside=[&](const Splat& splat){return insidePhoto(splat,k,w,h);};
    int inFrame=std::count_if(s.begin(),s.end(),inside);
    stage(2);
    while(inFrame>targetCount)reduce(s,k,edges,w,h,lateralOffset,inFrame);
    lap("merge_pairs");stage(3);
    const int beforeCrop=static_cast<int>(s.size());
    s.erase(std::remove_if(s.begin(),s.end(),[&](const Splat& splat){return !inside(splat);}),s.end());
    if(inFrame!=static_cast<int>(s.size()) || inFrame<=100 || inFrame>targetCount)
        throw std::runtime_error("Invalid in-frame Gaussian count");
    MERGE_LOG("FRAMED_BUDGET before_crop=%d retained=%d\n",beforeCrop,inFrame);
    std::vector<float> rows(s.size()*14);
    twoRanges(int(s.size()),[&](int begin,int end){
        for(int i=begin;i<end;++i){auto row=encode(s[i]);std::copy(row.begin(),row.end(),rows.begin()+i*14);}
    });
    std::vector<Splat>().swap(s);auto merged=Clock::now();lap("encode");stage(4);
    auto colors=refine(project(rows.data(),inFrame,k),rgb,w,h);
    lap("final_fit");stage(5);
    writeOutput(output,rows,colors);auto end=Clock::now();auto ms=[](auto t){return std::chrono::duration<double,std::milli>(t).count();};
    MERGE_LOG("MERGE_DONE protected=%d guide_ms=%.0f merge_ms=%.0f fit_save_ms=%.0f\n",pinned,ms(fitted-start),ms(merged-fitted),ms(end-merged));
    return inFrame;
}
}
#ifdef __ANDROID__
extern "C" JNIEXPORT jint JNICALL Java_com_example_spatialphoto_data_repository_VisibilityMerge_merge(JNIEnv* env,jobject,jstring src,jstring dst,jintArray pixels,jint w,jint h,jfloatArray intrinsics,jobject progress){
    try{
        if(w<=0||h<=0||w>2048||h>2048||env->GetArrayLength(pixels)!=w*h||env->GetArrayLength(intrinsics)!=4)throw std::runtime_error("Invalid capture dimensions");
        auto javaString=[&](jstring s){const char* raw=env->GetStringUTFChars(s,nullptr);if(!raw)throw std::bad_alloc();std::string result(raw);env->ReleaseStringUTFChars(s,raw);return result;};
        auto input=javaString(src),output=javaString(dst);float k[4];env->GetFloatArrayRegion(intrinsics,0,4,k);
        std::vector<jint> bitmap(w*h);env->GetIntArrayRegion(pixels,0,w*h,bitmap.data());if(env->ExceptionCheck())return 0;
        for(int c=0;c<4;c++)if(!std::isfinite(k[c])||(c<2&&k[c]<=0))throw std::runtime_error("Invalid capture calibration");
        std::vector<float> rgb(w*h*3);for(int i=0;i<w*h;i++)for(int c=0;c<3;c++)rgb[i*3+c]=((bitmap[i]>>(16-8*c))&255)/255.f;
        auto cls=env->GetObjectClass(progress);
        auto accept=env->GetMethodID(cls,"accept","(I)V");
        if(!accept)return 0;
        return runMerge(input,output,rgb,w,h,k,[&](int phase){
            env->CallVoidMethod(progress,accept,phase);
            if(env->ExceptionCheck())throw std::runtime_error("Postprocessing interrupted");
        });
    }catch(const std::exception& e){if(!env->ExceptionCheck())env->ThrowNew(env->FindClass("java/lang/IllegalStateException"),e.what());return 0;}
}
#endif
