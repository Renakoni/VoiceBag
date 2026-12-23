#pragma once
#include <onnxruntime_cxx_api.h>
#include <arm_neon.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <vector>

// Squaring makes sine invariant to integer multiples of pi. The reduced
// interval is [-pi/2,pi/2]; use libm outside the range of the FP32 reduction.
inline float32x4_t snake(float32x4_t x, float alpha, float inverse_beta) {
    const auto angle = vmulq_n_f32(x, alpha);
    float32x4_t sine;
    if (vmaxvq_f32(vabsq_f32(angle)) > 1024.f) {
        std::array<float, 4> lanes;
        vst1q_f32(lanes.data(), angle);
        for (auto &v : lanes) v = std::sin(v);
        sine = vld1q_f32(lanes.data());
    } else {
        const auto turns = vrndnq_f32(vmulq_n_f32(angle, 0.3183098861837907f));
        auto r = vfmsq_n_f32(angle, turns, 3.1415927410125732f);
        r = vfmaq_n_f32(r, turns, 8.742277657347586e-8f);
        const auto r2 = vmulq_f32(r, r);
        auto p = vdupq_n_f32(1.f / 6227020800.f);
        for (float c : {-1.f/39916800.f, 1.f/362880.f, -1.f/5040.f, 1.f/120.f, -1.f/6.f, 1.f})
            p = vfmaq_f32(vdupq_n_f32(c), r2, p);
        sine = vmulq_f32(r, p);
    }
    return vfmaq_n_f32(x, vmulq_f32(sine, sine), inverse_beta);
}

struct SnakeFirKernel {
    struct Rows {
        const float *x, *alpha, *inverse_beta, *up, *down;
        float *y;
        size_t frames;
    };

    static void row(void *context, size_t channel) {
        const auto &a = *static_cast<Rows *>(context);
        const size_t n = a.frames;
        const float *x = a.x + channel*n;
        float *y = a.y + channel*n;
        thread_local std::vector<float> scratch;
        // Four extra samples at each end also cover the final partial NEON lane.
        const size_t padded = (n + 3) & ~size_t(3);
        scratch.resize(padded + 6 + 2*padded + 12);
        float *src = scratch.data(), *filtered = src + padded + 6;
        std::fill_n(src, 3, x[0]);
        std::copy_n(x, n, src + 3);
        std::fill(src + 3 + n, filtered, x[n-1]);
        for (size_t t = 0; t < n; t += 4) {
            auto even = vdupq_n_f32(0), odd = vdupq_n_f32(0);
            for (int k = 0; k < 6; ++k) {
                even = vfmaq_n_f32(even, vld1q_f32(src+t+k), a.up[11-2*k]);
                odd = vfmaq_n_f32(odd, vld1q_f32(src+t+k+1), a.up[10-2*k]);
            }
            float32x4x2_t pair{{snake(vaddq_f32(even, even), a.alpha[channel], a.inverse_beta[channel]),
                                snake(vaddq_f32(odd, odd), a.alpha[channel], a.inverse_beta[channel])}};
            vst2q_f32(filtered+5+2*t, pair);
        }
        std::fill_n(filtered, 5, filtered[5]);
        std::fill(filtered+5+2*n, filtered+2*padded+12, filtered[4+2*n]);
        for (size_t t = 0; t < n; t += 4) {
            auto sum = vdupq_n_f32(0);
            for (int k = 0; k < 6; ++k) {
                const auto pair = vld2q_f32(filtered+2*(t+k));
                sum = vfmaq_n_f32(sum, pair.val[0], a.down[2*k]);
                sum = vfmaq_n_f32(sum, pair.val[1], a.down[2*k+1]);
            }
            if (t + 4 <= n) vst1q_f32(y+t, sum);
            else {
                std::array<float,4> last;
                vst1q_f32(last.data(), sum);
                std::copy_n(last.data(), n-t, y+t);
            }
        }
    }

    void Compute(OrtKernelContext *raw) {
        Ort::KernelContext ctx(raw);
        auto input = ctx.GetInput(0);
        auto shape = input.GetTensorTypeAndShapeInfo().GetShape();
        if (shape.size() != 3 || shape[0] != 1 || shape[1] <= 0 || shape[2] <= 0)
            throw std::invalid_argument("SnakeFIR expects one channel-major segment");
        for (size_t i = 1; i < 5; ++i)
            if (ctx.GetInput(i).GetTensorTypeAndShapeInfo().GetElementCount() != static_cast<size_t>(i <= 2 ? shape[1] : 12))
                throw std::invalid_argument("Invalid SnakeFIR constants");
        auto output = ctx.GetOutput(0, shape);
        Rows rows{input.GetTensorData<float>(), ctx.GetInput(1).GetTensorData<float>(),
            ctx.GetInput(2).GetTensorData<float>(), ctx.GetInput(3).GetTensorData<float>(),
            ctx.GetInput(4).GetTensorData<float>(), output.GetTensorMutableData<float>(), static_cast<size_t>(shape[2])};
        ctx.ParallelFor(row, shape[1], 0, &rows);
    }
};

struct SnakeFirOp : Ort::CustomOpBase<SnakeFirOp, SnakeFirKernel> {
    void *CreateKernel(const OrtApi &, const OrtKernelInfo *) const { return new SnakeFirKernel; }
    const char *GetName() const { return "SnakeFIR"; }
    size_t GetInputTypeCount() const { return 5; }
    size_t GetOutputTypeCount() const { return 1; }
    ONNXTensorElementDataType GetInputType(size_t) const { return ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT; }
    ONNXTensorElementDataType GetOutputType(size_t) const { return ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT; }
};
