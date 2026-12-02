#pragma once
#include <onnxruntime_cxx_api.h>
#include <android/log.h>
#include <fcntl.h>
#include <sys/file.h>
#include <sys/system_properties.h>
#include <unistd.h>
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <filesystem>
#include <fstream>
#include <future>
#include <memory>
#include <random>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include "sampling.h"

namespace omni {
namespace fs = std::filesystem;
using Clock = std::chrono::steady_clock;
inline double ms(Clock::time_point t) {
    return std::chrono::duration<double,std::milli>(Clock::now()-t).count();
}
template<class T> std::vector<T> read(const fs::path& p) {
    auto bytes = fs::file_size(p);
    if (bytes % sizeof(T)) throw std::runtime_error("Invalid data size: " + p.string());
    std::vector<T> v(bytes / sizeof(T));
    std::ifstream f(p, std::ios::binary);
    if (!f.read(reinterpret_cast<char*>(v.data()), bytes)) throw std::runtime_error("Cannot read " + p.string());
    return v;
}
template<class T> void write(const fs::path& p, const std::vector<T>& v) {
    std::ofstream f(p,std::ios::binary);
    if (!f.write(reinterpret_cast<const char*>(v.data()), v.size()*sizeof(T))) throw std::runtime_error("Cannot write "+p.string());
}
template<class T> Ort::Value tensor(std::vector<T>& v, std::initializer_list<int64_t> dims) {
    static auto memory = Ort::MemoryInfo::CreateCpu(OrtArenaAllocator, OrtMemTypeDefault);
    return Ort::Value::CreateTensor<T>(memory,v.data(),v.size(),dims.begin(),dims.size());
}
class Stage {
    Ort::Session session{nullptr};
    std::vector<std::string> names;
    std::vector<const char*> inputs;
    std::string output;
public:
    Stage(Ort::Env& env, fs::path path, const std::string& route) {
        struct ContextLock {
            int fd=-1;
            ~ContextLock(){if(fd>=0)::close(fd);}
        } lock;
        fs::path cache,temp,source=path;
        Ort::SessionOptions opt;
        opt.SetIntraOpNumThreads(route=="cpu" ? 5 : 1);
        opt.AddConfigEntry("session.intra_op.allow_spinning","0");
        opt.SetGraphOptimizationLevel(route=="cpu" ? ORT_ENABLE_ALL : ORT_ENABLE_BASIC);
        if (route!="cpu") {
            std::unordered_map<std::string,std::string> props;
            props["backend_path"] = route=="htp" ? "libQnnHtp.so" : "libQnnGpu.so";
            if (route=="htp") {
                props["htp_performance_mode"]="burst";
                props["enable_htp_fp16_precision"]="1";
                props["htp_graph_finalization_optimization_mode"]="3";
                if (std::getenv("OMNI_PROFILE")) {
                    props["profiling_level"]="detailed";
                    props["profiling_file_path"]=path.string()+".csv";
                }
                // Device-local caches are keyed by source identity and runtime version.
                auto stamp = std::chrono::duration_cast<std::chrono::nanoseconds>(fs::last_write_time(path).time_since_epoch());
                auto key = std::to_string(fs::file_size(path))+"-"+std::to_string(stamp.count());
                char build[PROP_VALUE_MAX]={};
                __system_property_get("ro.vendor.build.fingerprint",build);
                cache=path.string()+"."+OrtGetApiBase()->GetVersionString()+".qnn242-v75-"+
                      std::to_string(std::hash<std::string>{}(build))+"."+key+".ctx.onnx";
                lock.fd=::open((cache.string()+".lock").c_str(),O_CREAT|O_RDWR,0600);
                if(lock.fd<0 || flock(lock.fd,LOCK_EX)!=0) throw std::runtime_error("Cannot lock HTP context "+cache.string());
                if(fs::exists(cache))path=cache;
            } else if (route!="gpu") throw std::runtime_error("Unknown backend: "+route);
            opt.AppendExecutionProvider("QNN",props);
            opt.AddConfigEntry("session.disable_cpu_ep_fallback","1");
        }
        if(!cache.empty() && path==cache) {
            try {session=Ort::Session(env,path.c_str(),opt);}
            catch(const Ort::Exception& ex){
                __android_log_print(ANDROID_LOG_WARN,"OmniVoice","Recompiling unreadable context: %s",ex.what());
                path=source;
            }
        }
        if(!session) {
            if(!cache.empty()){
                temp=cache.string()+"."+std::to_string(getpid())+".tmp.onnx";
                opt.AddConfigEntry("ep.context_enable","1");
                opt.AddConfigEntry("ep.context_embed_mode","1");
                opt.AddConfigEntry("ep.context_file_path",temp.c_str());
            }
            try {
                session=Ort::Session(env,path.c_str(),opt);
                if(!temp.empty())fs::rename(temp,cache);
            } catch(...) {
                if(!temp.empty()){std::error_code ec;fs::remove(temp,ec);}
                throw;
            }
        }
        Ort::AllocatorWithDefaultOptions allocator;
        for (size_t i=0;i<session.GetInputCount();++i)
            names.emplace_back(session.GetInputNameAllocated(i,allocator).get());
        for (auto& name:names) inputs.push_back(name.c_str());
        output=session.GetOutputNameAllocated(0,allocator).get();
    }
    Ort::Value run(const Ort::Value* values, size_t count) {
        const char* out=output.c_str();
        auto result=session.Run(Ort::RunOptions{nullptr},inputs.data(),values,count,&out,1);
        return std::move(result.front());
    }
    int rows() const {
        auto type=session.GetInputTypeInfo(0);
        return type.GetTensorTypeAndShapeInfo().GetShape().at(0);
    }
};

// Match the 16-bit pydub silence gate, 10 ms search increment, and kept margins.
inline std::vector<float> trim(std::vector<float> in, int middle,int leading,int trailing) {
    constexpr int hop=240;
    std::vector<double> power(in.size()+1,0);
    for (size_t i=0;i<in.size();++i) {
        int16_t s=static_cast<int16_t>(std::clamp(in[i]*32768.f,-32768.f,32767.f));
        in[i]=s/32768.f;
        power[i+1]=power[i]+double(s)*s;
    }
    auto quiet=[&](int a,int b){return b>a && power[b]-power[a] < double(104*104)*(b-a);};
    int size=in.size(), window=middle*24;
    std::vector<std::pair<int,int>> ranges;
    for(int i=0;i+window<=size;i+=hop) if(quiet(i,i+window)){
        if(ranges.empty()||i>ranges.back().second) ranges.emplace_back(i,i+window);
        else ranges.back().second=i+window;
    }
    std::vector<float> kept;
    int begin=0;
    for(auto [a,b]:ranges) {
        int left=a==0?0:a+window, right=b==size?size:b-window;
        if(left>=right) continue;
        kept.insert(kept.end(),in.begin()+begin,in.begin()+left);
        begin=right;
    }
    kept.insert(kept.end(),in.begin()+begin,in.end());
    auto quiet_edge=[&](int i){
        double sum=0;
        for(int j=i;j<i+hop;++j) sum+=double(kept[j])*kept[j];
        return sum<hop*(104.0/32768)*(104.0/32768);
    };
    int a=0,b=kept.size();
    while(a+hop<=b && quiet_edge(a)) a+=hop;
    while(b-hop>=a && quiet_edge(b-hop)) b-=hop;
    a=std::max(0,a-leading*24); b=std::min<int>(kept.size(),b+trailing*24);
    return {kept.begin()+a,kept.begin()+b};
}
inline std::vector<float> postprocess(std::vector<float> pcm,float rms,bool trimSilence) {
    if(trimSilence) pcm=trim(std::move(pcm),500,100,100);
    if(pcm.empty()) throw std::runtime_error("Decoder output is silent");
    float peak=0;
    for(float s:pcm) peak=std::max(peak,std::abs(s));
    float scale=rms<0 ? (peak>1e-6f ? 0.5f/peak : 1.f) : std::min(1.f,rms/0.1f);
    int fade=std::min<int>(2400,pcm.size()/2);
    for(int i=0;i<int(pcm.size());++i) {
        int edge=std::min(i,int(pcm.size()-1-i));
        pcm[i]*=scale*(edge<fade && fade>1 ? float(edge)/(fade-1) : 1.f);
    }
    pcm.insert(pcm.begin(),2400,0.f); pcm.resize(pcm.size()+2400);
    return pcm;
}
struct Audio {
    std::vector<int32_t> codes;
    std::vector<float> pcm;
    double blocks_ms=0,head_ms=0,sampling_ms=0,decode_ms=0;
};
using Stages=std::vector<std::unique_ptr<Stage>>;
inline fs::path graph_path(const fs::path& dir,const std::string& name) {
    auto shared=dir.parent_path()/"graphs"/(dir.filename().string()+"-"+name);
    return fs::exists(shared)?shared:dir/name;
}
inline Stages load_blocks(Ort::Env& env,const fs::path& dir,const std::string& route,int first,int end) {
    Stages stages;
    for(int i=first;i<end;i+=4) stages.emplace_back(std::make_unique<Stage>(env,graph_path(dir,"block-"+std::to_string(i)+".onnx"),route));
    return stages;
}
struct Lane {
    std::vector<float> hidden,cosine,sine,mask;
    int size;
    Lane(int size,int valid):hidden(size*1024),cosine(size*128),sine(size*128),mask(size*size,-10000.f),size(size){
        for(int i=0;i<size;++i){
            mask[i*size+i]=0;
            if(i<valid) std::fill_n(mask.data()+i*size,valid,0.f);
            for(int k=0;k<128;++k){
                double a=i*std::pow(1.e6,-2.*(k%64)/128.);
                cosine[i*128+k]=std::cos(a);sine[i*128+k]=std::sin(a);
            }
        }
    }
    Ort::Value run(const Stages& stages,Ort::Value input) {
        Ort::Value in[]={std::move(input),tensor(cosine,{size,1,128}),tensor(sine,{size,1,128}),tensor(mask,{1,size,size})};
        for(auto& block:stages) in[0]=block->run(in,4);
        return std::move(in[0]);
    }
    Ort::Value input(const float* rows) {
        std::copy_n(rows,hidden.size(),hidden.data());
        return tensor(hidden,{size,1024});
    }
};
class Engine {
    Ort::Env env{ORT_LOGGING_LEVEL_WARNING,"omnivoice"};
    std::vector<float> audio;
    std::ifstream text;
    Stages blocks,uncondGpu,uncondHtp;
    std::unique_ptr<Stage> head,decoder,sampler,compactHead;
    int n,partition=0;
public:
    Engine(const fs::path& root,int bucket,const std::string& route):
      audio(read<float>(root/"audio.f32")),text(root/"text.f32",std::ios::binary),n(bucket) {
        auto dir=root/("b"+std::to_string(n));
        if(!text || audio.size()!=8*1025*1024) throw std::runtime_error("Incomplete embedding assets");
        const char* variant=std::getenv("OMNI_VARIANT");
        auto body=variant ? root/variant/dir.filename() : dir;
        std::ifstream layout(body/"partition.txt");layout>>partition;
        std::ifstream lanes(body/"lanes.txt");
        int gpuLayers=0;
        if(route=="htp" && lanes>>partition>>gpuLayers) {
            if(partition<=0||partition>=n||gpuLayers<=0||gpuLayers>28||gpuLayers%4)
                throw std::runtime_error("Invalid parallel CFG layout");
            auto laneDir=[&](int size){
                auto s=body.parent_path()/("s"+std::to_string(size));
                return fs::exists(graph_path(s,"block-0.onnx"))?s:body.parent_path()/("b"+std::to_string(size));
            };
            blocks=load_blocks(env,laneDir(partition),"htp",0,28);
            uncondGpu=load_blocks(env,laneDir(n-partition),"gpu",0,gpuLayers);
            uncondHtp=load_blocks(env,laneDir(n-partition),"htp",gpuLayers,28);
        } else {
            blocks=load_blocks(env,body,route,0,28);
        }
        if(blocks.empty()) throw std::runtime_error("Missing backbone");
        if(route=="htp" && fs::exists(graph_path(body,"compact.onnx"))) compactHead=std::make_unique<Stage>(env,graph_path(body,"compact.onnx"),"gpu");
        else if(fs::exists(graph_path(body,"sample.onnx"))) sampler=std::make_unique<Stage>(env,graph_path(body,"sample.onnx"),"gpu");
        else {
            auto headPath=graph_path(body,"head.onnx");
            head=std::make_unique<Stage>(env,fs::exists(headPath)?headPath:graph_path(dir,"head.onnx"),"gpu");
        }
        auto dac=root/"codec/higgs_decoder.onnx";
        if(std::getenv("OMNI_DAC_FP16")) dac=root/"codec/decoder16.onnx";
        decoder=std::make_unique<Stage>(env,dac,"cpu");
    }
    Audio generate(const std::vector<int>& ids,const std::vector<int32_t>& ref,int t,float rms,
                   uint32_t seed,const std::vector<float>& uniform,int steps,
                   float guidanceScale,float positionTemperature,bool trimSilence) {
        int r=ref.size()/8,p=ids.size(),c=p+r+t;
        int u=partition?partition:c;
        if(t<1 || steps<1 || p<1 || c>u || u+t>n || ref.size()%8 ||
           (!uniform.empty() && uniform.size()!=size_t(steps*8*t))) throw std::runtime_error("Invalid request dimensions");
        if(sampler && guidanceScale!=2.f) throw std::runtime_error("The fused sampling graph requires guidance scale 2.0");
        for(int v:ref) if(v<0||v>=1024) throw std::runtime_error("Invalid reference code");
        std::vector<float> hidden(n*1024,0),cosine(n*128),sine(n*128),mask(n*n,-10000);
        for(int i=0;i<p;++i) {
            if(ids[i]<0||ids[i]>=151676) throw std::runtime_error("Invalid text token");
            text.seekg(int64_t(ids[i])*1024*sizeof(float));
            if(!text.read(reinterpret_cast<char*>(&hidden[i*1024]),1024*sizeof(float))) throw std::runtime_error("Text embedding read failed");
        }
        auto embed=[&](float* dst,const std::vector<int32_t>& tokens,int frames,int frame){
            for(int cb=0;cb<8;++cb){
                auto row=&audio[(cb*1025+tokens[cb*frames+frame])*1024];
                if(cb==0) std::copy_n(row,1024,dst);
                else for(int d=0;d<1024;++d) dst[d]+=row[d];
            }
        };
        for(int i=0;i<r;++i) embed(&hidden[(p+i)*1024],ref,r,i);
        for(int i=0;i<n;++i){
            int pos=i<u?i:i-u;
            for(int k=0;k<128;++k){
                double angle=pos*std::pow(1.e6,-2.*(k%64)/128.);
                cosine[i*128+k]=std::cos(angle); sine[i*128+k]=std::sin(angle);
            }
            for(int j=0;j<n;++j) if((i<c&&j<c)||(i>=u&&i<u+t&&j>=u&&j<u+t)||i==j) mask[i*n+j]=0;
        }
        Audio result;
        auto& codes=result.codes;
        codes.assign(8*t,1024);
        std::mt19937 rng(seed);
        std::uniform_real_distribution<float> rand(0.f,1.f);
        const float positionDivisor=std::max(1.f,positionTemperature);
        const float positionNoiseScale=std::min(1.f,positionTemperature);
        std::vector<float> noise(t*8),scores(t*8);
        std::vector<int> order(t*8),pred(t*8);
        int cap=sampler?sampler->rows()/2:(compactHead?compactHead->rows()/2:0);
        if(cap && t>cap) throw std::runtime_error("Output exceeds sampler bucket");
        std::vector<float> compact(cap*2*1024,0);
        std::unique_ptr<Lane> cond,uncond;
        std::vector<float> joined;
        if(!uncondGpu.empty()){
            cond=std::make_unique<Lane>(u,c);uncond=std::make_unique<Lane>(n-u,t);joined.resize(n*1024);
        }
        int remaining=8*t;
        for(int step=0;step<steps;++step) {
            for(int i=0;i<t;++i){
                auto dst=&hidden[(p+r+i)*1024];
                embed(dst,codes,t,i);
                std::copy_n(dst,1024,&hidden[(u+i)*1024]);
            }
            Ort::Value in[]={tensor(hidden,{n,1024}),tensor(cosine,{n,1,128}),tensor(sine,{n,1,128}),tensor(mask,{1,n,n})};
            auto start=Clock::now();
            if(cond) {
                auto prefix=std::async(std::launch::async,[&]{
                    return uncond->run(uncondGpu,uncond->input(&hidden[u*1024]));
                });
                auto conditional=cond->run(blocks,cond->input(hidden.data()));
                auto unconditional=uncond->run(uncondHtp,prefix.get());
                std::copy_n(conditional.GetTensorData<float>(),u*1024,joined.data());
                std::copy_n(unconditional.GetTensorData<float>(),(n-u)*1024,&joined[u*1024]);
                in[0]=tensor(joined,{n,1024});
            } else {
                for(auto& block:blocks) in[0]=block->run(in,4);
            }
            result.blocks_ms+=ms(start);
            start=Clock::now();
            Ort::Value logits{nullptr};
            if(cap) {
                auto h=in[0].GetTensorData<float>();
                std::copy_n(h+(p+r)*1024,t*1024,compact.data());
                std::copy_n(h+u*1024,t*1024,compact.data()+cap*1024);
                auto packed=tensor(compact,{cap*2,1024});
                logits=(sampler?sampler:compactHead)->run(&packed,1);
            } else logits=head->run(in,1);
            result.head_ms+=ms(start);
            start=Clock::now();
            auto data=logits.GetTensorData<float>();
            if(positionTemperature>0.f) {
                for(int i=0;i<t*8;++i) noise[i]=uniform.empty()?rand(rng):uniform[step*t*8+i];
            }
            auto select=[&](int first,int end){
                float row[1025];
                for(int i=first;i<end;++i){
                    order[i]=i;
                    if(codes[i]!=1024){scores[i]=-INFINITY;continue;}
                    int cb=i/t,frame=i%t;
                    float confidence;
                    if(sampler) {
                        auto pair=data+(frame*8+cb)*2;
                        pred[i]=int(pair[0]);confidence=pair[1];
                    } else {
                        auto cond=data+((cap?0:p+r)+frame)*8200+cb*1025;
                        auto uncond=data+((cap?cap:u)+frame)*8200+cb*1025;
                        float vmax;
                        int best=guided_row(cond,uncond,row,vmax,guidanceScale);
                        pred[i]=best;
                        confidence=row[best]-vmax-std::log(sum_exp(row,vmax));
                    }
                    scores[i]=confidence-cb*5.f;
                    if(positionTemperature>0.f) {
                        // Scale scores and noise together to avoid overflow at very low temperatures.
                        scores[i]=scores[i]/positionDivisor-positionNoiseScale*std::log(-std::log(noise[i]+1e-10f)+1e-10f);
                    }
                }
            };
            if(sampler) select(0,8*t);
            else {
                std::thread workers[3];
                for(int k=0;k<3;++k) workers[k]=std::thread(select,k*2*t,(k+1)*2*t);
                select(6*t,8*t);
                for(auto& th:workers) th.join();
            }
            auto shift=[&](int s){float u=float(s)/steps;return 0.1f*u/(1.f-0.9f*u);};
            int count=step+1==steps?remaining:std::min(remaining,int(std::ceil(8*t*(shift(step+1)-shift(step)))));
            std::partial_sort(order.begin(),order.begin()+count,order.end(),[&](int a,int b){return scores[a]>scores[b];});
            for(int j=0;j<count;++j){
                int i=order[j];
                if(!std::isfinite(scores[i])) throw std::runtime_error("Non-finite logits at step "+std::to_string(step));
                codes[i]=pred[i];
            }
            remaining-=count;
            result.sampling_ms+=ms(start);
        }
        auto start=Clock::now();
        std::vector<int64_t> longs(codes.begin(),codes.end());
        auto input=tensor(longs,{8,1,t});
        auto decoded=decoder->run(&input,1);
        auto ptr=decoded.GetTensorData<float>();
        result.pcm=postprocess({ptr,ptr+decoded.GetTensorTypeAndShapeInfo().GetElementCount()},rms,trimSilence);
        result.decode_ms=ms(start);
        return result;
    }
};
}
