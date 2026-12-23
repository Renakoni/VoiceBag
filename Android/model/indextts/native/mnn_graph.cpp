#include "mnn_graph.h"
#include <stdexcept>

MnnGraph::MnnGraph(const std::string &model, bool opencl, int threads, const std::string &cache)
    : interpreter(MNN::Interpreter::createFromFile(model.c_str())), cacheEnabled(opencl && !cache.empty()) {
    if (!interpreter) throw std::runtime_error("Cannot read " + model);
    interpreter->setSessionMode(MNN::Interpreter::Session_Resize_Defer);
    MNN::BackendConfig config;
    config.precision = MNN::BackendConfig::Precision_High;
    MNN::ScheduleConfig schedule;
    schedule.type = opencl ? MNN_FORWARD_OPENCL : MNN_FORWARD_CPU;
    schedule.backupType = MNN_FORWARD_CPU;
    schedule.backendConfig = &config;
    if (opencl) schedule.mode = MNN_GPU_MEMORY_BUFFER | MNN_GPU_TUNING_FAST;
    else schedule.numThread = threads;
    if (cacheEnabled) interpreter->setCacheFile(cache.c_str());
    session = interpreter->createSession(schedule);
    int backends[2]{};
    if (!session || !interpreter->getSessionInfo(session, MNN::Interpreter::BACKENDS, backends)
        || (backends[0] != schedule.type && (opencl || backends[0] != MNN_FORWARD_CPU_EXTENSION)))
        throw std::runtime_error("Requested primary backend unavailable for " + model);
}

void MnnGraph::shape(const char *name, std::vector<int> dims) {
    auto *t = interpreter->getSessionInput(session, name);
    if (!t) throw std::runtime_error(std::string("Missing input ") + name);
    if (t->shape() != dims) {
        interpreter->resizeTensor(t, dims);
        resized = true;
    }
}

void MnnGraph::prepare() {
    if (!resized) return;
    interpreter->resizeSession(session);
    int status = -1;
    if (!interpreter->getSessionInfo(session, MNN::Interpreter::RESIZE_STATUS, &status) || status)
        throw std::runtime_error("MNN could not allocate the requested shape");
    if (cacheEnabled) interpreter->updateCacheFile(session);
    resized = false;
}

void MnnGraph::set(const char *name, const void *data, size_t count) {
    auto *t = interpreter->getSessionInput(session, name);
    if (!t || static_cast<size_t>(t->elementSize()) != count || t->getType().bits != 32)
        throw std::runtime_error(std::string("Unexpected input shape/type for ") + name);
    std::unique_ptr<MNN::Tensor> host(MNN::Tensor::create(t->shape(), t->getType(), const_cast<void *>(data), MNN::Tensor::CAFFE));
    if (!t->copyFromHostTensor(host.get())) throw std::runtime_error(std::string("Upload failed for ") + name);
}

void MnnGraph::run() {
    if (interpreter->runSession(session) != MNN::NO_ERROR) throw std::runtime_error("MNN execution failed");
}

std::vector<float> MnnGraph::get(const char *name) {
    auto *t = interpreter->getSessionOutput(session, name);
    if (!t || t->getType() != halide_type_of<float>()) throw std::runtime_error(std::string("Invalid output ") + name);
    MNN::Tensor host(t, MNN::Tensor::CAFFE);
    if (!t->copyToHostTensor(&host)) throw std::runtime_error(std::string("Download failed for ") + name);
    return {host.host<float>(), host.host<float>() + host.elementSize()};
}
