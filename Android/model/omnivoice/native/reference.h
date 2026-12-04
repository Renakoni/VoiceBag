#pragma once
#include "engine.h"
#include <limits>
#include <numeric>

namespace omni {
// Torchaudio's default Hann-windowed sinc resampler. Keep the same tap grid
// and zero padding at the two edges of the recording.
inline std::vector<float> resample(const std::vector<float>& in,int from,int to) {
    if(from==to) return in;
    if(from<=0||to<=0) throw std::runtime_error("Invalid reference sampling rate");
    int gcd=std::gcd(from,to),a=from/gcd,b=to/gcd;
    double base=std::min(a,b)*0.99;
    int width=std::ceil(6*a/base);
    const auto outputSize = (int64_t(in.size())*to+from-1)/from;
    if (outputSize > std::numeric_limits<int>::max()) throw std::invalid_argument("Reference audio is too long");
    std::vector<float> out(outputSize);
    // Compute only phases actually used, with support limited to the 12 lobes.
    for(int phase=0;phase<b && phase<int(out.size());++phase) {
        int center=phase*int64_t(a)/b;
        std::vector<float> taps(2*width+1);
        for(int k=-width;k<=width;++k){
            double t=std::clamp((double(center+k)/a-double(phase)/b)*base,-6.,6.)*M_PI;
            taps[k+width]=std::pow(std::cos(t/12.),2)*(t==0?1:std::sin(t)/t)*base/a;
        }
        for(size_t pos=phase;pos<out.size();pos+=b) {
            int origin=(pos/b)*a+center;
            float sum=0;
            for(int k=std::max(-width,-origin);k<=std::min(width,int(in.size())-origin-1);++k)
                sum+=in[origin+k]*taps[k+width];
            out[pos]=sum;
        }
    }
    return out;
}
struct Voice {float rms; std::vector<int32_t> codes;};
inline Voice enroll(const fs::path& root,const std::vector<float>& mono,int rate,int maxFrames) {
    if(mono.empty()) throw std::invalid_argument("Empty reference audio");
    auto signal=resample(mono,rate,24000);
    double power=0;
    for(float v:signal) power+=double(v)*v;
    Voice voice{float(std::sqrt(power/signal.size())),{}};
    if (!std::isfinite(voice.rms) || voice.rms <= 0) throw std::invalid_argument("Reference audio is silent or invalid");
    if(voice.rms<0.1f) for(float& s:signal) s=(s*0.1f)/voice.rms;
    signal=trim(std::move(signal),200,100,200);
    const auto frames = signal.size()/960;
    if (frames == 0) throw std::invalid_argument("Reference contains no complete audio frame");
    if (frames > size_t(maxFrames)) throw std::invalid_argument("Reference audio is too long for OmniVoice");
    signal.resize(frames*960);
    auto low=resample(signal,24000,16000);
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING,"reference"};
    auto codec=root/"codec";
    auto encode=[&](std::string model, Ort::Value wave) {
        Stage stage(env,codec/(model+".onnx"));
        return stage.run(&wave,1);
    };
    Ort::Value feats[]={
        encode("acoustic_encoder",tensor(signal,{1,1,int64_t(signal.size())})),
        encode("semantic_encoder",tensor(low,{1,int64_t(low.size())}))
    };
    Stage quantizer(env,codec/"quantizer_encoder.onnx");
    auto output=quantizer.run(feats,2);
    auto data=output.GetTensorData<int64_t>();
    const auto codeCount = output.GetTensorTypeAndShapeInfo().GetElementCount();
    if (codeCount == 0 || codeCount % 8 != 0) throw std::runtime_error("Invalid reference encoder output length");
    voice.codes.assign(data,data+codeCount);
    return voice;
}
}
