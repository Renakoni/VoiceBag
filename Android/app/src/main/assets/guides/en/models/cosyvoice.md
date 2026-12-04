Ported from FunAudioLLM's open-source [CosyVoice](https://github.com/FunAudioLLM/CosyVoice) third-generation release, CosyVoice3-0.5B-2512. Designed for natural multilingual speech and low-latency zero-shot cloning, it offers a strong balance of speed and fidelity on mobile. VoiceBox runs the `0.5B` Q4 weights faster than real time on GPU, with 9 languages, streaming playback, automatic long-text splitting, and both official and cloned voices.

## Voices and usage

- **Official voice**: **Fun-CosyVoice3-0.5B Q4** bundles an official reference voice so you can tap and generate right away.
- **Zero-shot cloning**: Tap **Clone voice** and provide reference audio with its matching transcript to clone a voice. The first run with a new recording extracts and caches speaker features for reuse.

Supports Chinese, English, Japanese, Korean, German, Spanish, French, Italian, and Russian.

## Quick start

1. On **Models**, install the **Fun-CosyVoice3-0.5B** components, and download **Fun-CosyVoice3-0.5B Q4** on **Voices**.
2. Tap the official voice directly, or tap **Clone voice** to add reference audio and its transcript.
3. On **Create**, enter text, choose **Full audio** or **Stream**, and generate.

> The very first run builds an OpenCL cache and takes noticeably longer; later runs run at normal speed.

## Performance and device fit

Requires Android 12+ ARM64 devices, supporting CPU, OpenCL GPU, and Snapdragon NPU acceleration, outputting 24 kHz audio with streaming playback.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 0.730 | 0.610 |
| GPU + NPU | 0.868 | 0.650 |

On flagship Adreno GPUs, pure GPU is typically faster than enabling NPU.
