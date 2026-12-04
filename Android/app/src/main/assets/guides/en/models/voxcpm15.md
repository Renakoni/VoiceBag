Ported from OpenBMB's open-source [VoxCPM](https://github.com/OpenBMB/VoxCPM), developed by ModelBest and Tsinghua University NLP Lab. Using a tokenizer-free end-to-end diffusion architecture, it generates crisp 44.1 kHz Chinese and English speech with strong acoustic detail. VoiceBox runs the official `Q8_0` weights faster than real time on GPU alone, supporting a built-in default voice, zero-shot cloning, and streaming playback.

## Voices and usage

- **Default voice**: Ready to use immediately after downloading the official weights; leaving both reference audio and transcript blank in **Clone voice** also uses the default voice.
- **Zero-shot cloning**: Reference audio and transcript must be provided together. Use 3 to 10 seconds of clean speech, and avoid ultra-short ~0.1 s or truncated clips when Snapdragon NPU is enabled.

Supports Chinese and English.

## Quick start

1. On **Models**, install the **VoxCPM 1.5** components, and download **VoxCPM 1.5** on **Voices**.
2. Tap the official voice to try it right away, or tap **Clone voice** to add reference audio and its transcript.
3. On **Create**, enter Chinese or English text, choose **Full audio** or **Stream**, and generate.

> Very long single inputs can exceed the model context limit; split long text into shorter paragraphs if needed.

## Performance and device fit

Requires Android 12+ ARM64 devices, supporting CPU, OpenCL GPU, and Snapdragon NPU acceleration, outputting 44.1 kHz audio with streaming playback.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 0.861 | 0.865 |
| GPU + NPU | 0.504 | 0.462 |
