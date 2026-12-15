# MediaTek Dimensity (Mali / Immortalis) notes — CosyVoice3-0.5B

This document records what was measured on a real MediaTek Dimensity device, what
is enabled by default, what is known to be broken, and which settings can be
tuned without rebuilding the bridge.

## Tested device

| Item | Value |
|---|---|
| Device | Redmi K80 Ultra (`dali`, 25060RK16C), Android 17 (API 37), arm64-v8a, 16 GB |
| SoC | MediaTek **MT6991** (Dimensity 9400 series), 4×A720 + 3×X4 + 1×X925 |
| GPU | **Mali-G925-Immortalis MC12 r0p1** |
| OpenCL | 3.0 `FULL_PROFILE`, driver `v1.r49p1-03bet0.4505ac1771886c7c25f13653ad4cdff7`, 12 CU, 32 KB local memory, `cl_khr_fp16`, `cl_khr_subgroups` |
| App | VoiceBag 1.3.0 (versionCode 19), CosyVoice bridge v7 (`int8mm`) |
| Model | CosyVoice3-0.5B Q4 (`model.gguf` 1.24 GB + acoustic MNN/ORT graphs) |

## Execution paths

- **GPU (default on Dimensity)**: ggml CPU for the LLM, **MNN OpenCL** for the two-step Flow
  graph (Buffer + Wide tuning + `Precision_High`), ONNX Runtime CPU for the conditioner and
  HiFT vocoder. The QNN / Hexagon HTP mode is skipped on MediaTek (`hexagonArch <= 0`).
- **CPU fallback**: works but is not practical on this device — the acosyvoice.cpp Flow/HiFT
  path is scalar on non-x86 (no SIMDe) and did not finish a 2.8 s clip within 10 minutes.
- **NPU/APU**: there is no working MediaTek path. The shipped `libonnxruntime.so` only
  contains CPU + QNN execution providers (no NNAPI / XNNPACK), `libMNN.so` has no
  NeuroPilot backend, and `OmniVoice` requires Qualcomm QNN GPU. NNAPI is deprecated on
  current Android releases. NPU stays "unsupported / experimental" for Dimensity.

## Measured results (warm process, same worker, second request)

| Voice | Reference | Flow frames | Audio | Wall | RTF |
|---|---|---:|---:|---:|---:|
| Official voice | bundled 4 s prompt (87 tok / 174 frames) | 366 | 3.84 s | 4.18 s | **1.09** |
| Cloned voice (JA transcript) | 17.3 s reference (433 tok / 866 frames) | 1008 | 2.84 s | 10.6 s | **3.73** |

Cold first request (new process) adds ~1.0 s model load and ~3.7 s of MNN OpenCL
kernel/cache preparation, e.g. 16.5 s for the 17.3 s clone case (RTF 5.8).

Phase breakdown of the 10.6 s warm clone run (`VB-DIMENSITY` logs):

| Stage | Time |
|---|---:|
| LLM (ggml, 4 threads) | 0.66 s |
| Flow conditioner (ORT CPU) | 0.01 s |
| Flow MNN OpenCL, 2 steps × (run 2.8 s + output read 1.8 s) | **9.2 s** |
| HiFT vocoder (ORT CPU, 6 threads) | 0.8 s |
| iSTFT | 2 ms |

The Flow graph is the bottleneck: its cost grows super-linearly with the frame
count (≈ O(n¹·⁶)), and the frame count is `prompt_frames + target_frames`.
A 17.3 s reference produces 866 prompt frames; the bundled 4 s reference only
174. **A 5–10 s reference is strongly recommended** — the bridge logs a warning
when `prompt_frames > 480`.

## Configuration verified on Mali-G925

| Knob | Default | Notes |
|---|---|---|
| `VOICEBOX_COSY_MNN_PRECISION` | 1 (`Precision_High`) | `0`/`2` (fp16 paths) produce all-NaN Flow output on real inputs — do not use |
| `VOICEBOX_COSY_MNN_MODE` | `0x44` (`BUFFER` + `TUNING_WIDE`) | `FAST`/`NONE` are slower in steady state; `IMAGE` (`0x84`) hangs in `resizeSession` |
| `VOICEBOX_COSY_MNN_TYPE` / `_BACKUP` | 3 (OpenCL) | Vulkan is not compiled into the shipped `libMNN.so` |
| `VOICEBOX_COSY_MNN_UPDATE_CACHE` | 1 | Cache writes are ~ms |
| `VOICEBOX_COSY_LLM_THREADS` | 4 | 6 threads was slower (0.78 s vs 0.65 s); keep one thread per big core |
| `VOICEBOX_COSY_ORT_THREADS` | 6 | 4 ≈ 6; 8/8 (LLM+ORT) was much slower overall (13.9 s) |
| `VOICEBOX_COSY_ORT_ALL_OPT` / `_ORT_SPIN` | 0 | Enabling gave no measurable gain |
| `VOICEBOX_COSY_AFFINITY` | 0 (off) | Pinning all threads to the big cluster gave no gain |

OpenCL cache files are now named `flow-opencl-<sha256 prefix>.cache`, keyed by SoC,
hardware, ABI, Android SDK, build fingerprint and the MNN tuning environment
variables, so a cache built on another device/GPU or with another tuning profile
is never reused.

## Debugging

All new logs use the `VB-DIMENSITY` tag:

```bash
adb logcat -s VB-DIMENSITY
```

Some vendor builds (e.g. MIUI/HyperOS) hide third-party Info logs from `logcat`.
For those, set `VOICEBOX_COSY_TRACE=/path/to/trace.log` in the process environment
(or export it from the bridge's `CosyNative.load` during local debugging) to get
the same lines appended to a file.

Known caveat: during earlier testing on this device the **streaming** path
(`stream-gpu`) crashed repeatedly with a SIGSEGV inside `libMNN_CL.so`
(`MNN::Interpreter::runSession`), while the offline (`opencl`) path always
completed. The crash was not reproduced with standalone MNN harness runs, and
streaming on Mali is therefore currently **unverified**.
