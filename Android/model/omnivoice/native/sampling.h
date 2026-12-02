#pragma once
#include <arm_neon.h>
#include <cmath>

namespace omni {
inline int guided_row(const float* cond,const float* uncond,float* row,float& maximum,float guidanceScale){
    auto best=vdupq_n_f32(-INFINITY);
    for(int j=0;j<1024;j+=4){
        auto c=vld1q_f32(cond+j),u=vld1q_f32(uncond+j);
        auto x=vfmaq_n_f32(c,vsubq_f32(c,u),guidanceScale);
        vst1q_f32(row+j,x);best=vmaxq_f32(best,x);
    }
    row[1024]=cond[1024]+guidanceScale*(cond[1024]-uncond[1024]);
    float value=vmaxvq_f32(best);
    maximum=std::max(value,row[1024]);
    for(int j=0;j<1024;j+=4) {
        auto matches=vceqq_f32(vld1q_f32(row+j),vdupq_n_f32(value));
        if(vmaxvq_u32(matches)) {
            for(int k=0;k<4;++k) if(row[j+k]==value) return j+k;
        }
    }
    return 0;
}
// Sum exp(x - max) for the 1025 classes. Reduce the exponent into an integer
// power of two and a remainder in [-log(2)/2, log(2)/2] before evaluating.
inline float sum_exp(const float* row,float maximum) {
    float32x4_t acc=vdupq_n_f32(0);
    for(int j=0;j<1024;j+=4) {
        auto x=vmaxq_f32(vsubq_f32(vld1q_f32(row+j),vdupq_n_f32(maximum)),vdupq_n_f32(-80));
        auto k=vrndnq_f32(vmulq_n_f32(x,1.44269504089f));
        auto z=vfmsq_n_f32(x,k,0.69314718056f);
        auto poly=vfmaq_n_f32(vdupq_n_f32(1.f/120),z,1.f/720);
        poly=vfmaq_f32(vdupq_n_f32(1.f/24),z,poly);
        poly=vfmaq_f32(vdupq_n_f32(1.f/6),z,poly);
        poly=vfmaq_f32(vdupq_n_f32(0.5f),z,poly);
        poly=vfmaq_f32(vdupq_n_f32(1),z,poly);
        poly=vfmaq_f32(vdupq_n_f32(1),z,poly);
        auto bits=vshlq_n_s32(vaddq_s32(vcvtq_s32_f32(k),vdupq_n_s32(127)),23);
        acc=vfmaq_f32(acc,poly,vreinterpretq_f32_s32(bits));
    }
    return vaddvq_f32(acc)+std::exp(row[1024]-maximum);
}
}
