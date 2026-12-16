CosyVoice3-0.5B brings FunAudioLLM's third-generation [CosyVoice](https://github.com/FunAudioLLM/CosyVoice) release, CosyVoice3-0.5B-2512, to mobile with a strong balance of naturalness, speed, and multilingual cloning. Its `0.5B` Q4 weights run faster than real time on GPU across 9 languages, with streaming playback, automatic long-text splitting, an official voice, and custom cloning.

## Voices and usage

- **Official voice**: **CosyVoice3-0.5B** bundles an official reference voice so you can tap and generate right away.
- **Zero-shot cloning**: Tap **Clone voice** and provide reference audio with its matching transcript to clone a voice. The first run with a new recording extracts and caches speaker features for reuse.

Supports Chinese, English, Japanese, Korean, German, Spanish, French, Italian, and Russian.

## Quick start

1. On **Models**, install the **CosyVoice3-0.5B** components, and download **CosyVoice3-0.5B** on **Voices**.
2. Tap the official voice directly, or tap **Clone voice** to add reference audio and its transcript.
3. On **Create**, enter text, choose **Full audio** or **Stream**, and generate.

> The very first run builds an OpenCL cache and takes noticeably longer; subsequent generations run at normal speed.

## Performance and device fit

Requires an Android 12+ ARM64 device. Supports CPU, OpenCL GPU, and Snapdragon NPU acceleration, and outputs 24 kHz audio with streaming playback.

Benchmarked on a Xiaomi 14 with Snapdragon 8 Gen 3. An RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 0.730 | 0.610 |
| GPU + NPU | 0.868 | 0.650 |

On flagship Adreno GPUs, pure GPU is typically faster than enabling NPU.


### MediaTek Dimensity (Mali / Immortalis GPU)

- The working path is `CPU + OpenCL` with Buffer memory, Wide tuning and High precision by default. There is no MediaTek NPU/APU path (no usable inference entry point; not promised by default).
- Measured on a Redmi K80 Ultra (Dimensity 9400 / Mali-G925-Immortalis MC12, Android 17, bridge v7): the bundled 4 s official voice reaches RTF 1.09 when warm; a 17.3 s reference clone reaches RTF 3.73.
- **Use a 5–10 s reference recording.** Flow cost grows super-linearly with `prompt frames + target frames`: a 17.3 s reference (866 prompt frames) makes one Flow step ~4.6× slower than the 4 s reference (174 frames). A log warning is emitted when `prompt_frames > 480`.
- The first generation builds the OpenCL cache (~16 s including model load and kernel preparation); later requests with the same input shape reuse it inside the same process.
- Diagnostics: `adb logcat -s VB-DIMENSITY`; full measurements, verified-invalid settings and tunables are in `docs/DIMENSITY.md`.
