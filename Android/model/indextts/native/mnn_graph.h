#pragma once
#include <MNN/Interpreter.hpp>
#include <MNN/Tensor.hpp>
#include <memory>
#include <string>
#include <vector>

class MnnGraph {
public:
    MnnGraph(const std::string &model, bool opencl, int threads, const std::string &cache = {});
    void shape(const char *name, std::vector<int> dims);
    void prepare();
    void set(const char *name, const void *data, size_t count);
    void run();
    std::vector<float> get(const char *name);
private:
    std::unique_ptr<MNN::Interpreter> interpreter;
    MNN::Session *session;
    bool resized = true;
    bool cacheEnabled;
};
