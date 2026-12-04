Ported from the Qwen team's open-source [Qwen3-TTS](https://github.com/QwenLM/Qwen3-TTS), which pairs a compact 0.6B speech language model with a 12 Hz audio codec across 10 major languages. VoiceBox ships the official `0.6B-Base` Q4_K_M weights for a small footprint, fast first-audio latency, streaming playback, direct no-reference reading, zero-shot and cross-lingual cloning, and on-device `.safetensors` import.

## Voices and usage

- **Direct reading**: Download **Qwen3-TTS-0.6B Q4** to speak right away with no reference audio, reaching first audio in about 0.3 seconds.
- **Zero-shot cloning**: Reference audio and transcript are both optional, though entering a transcript requires matching audio. Same-language audio and transcript run full in-context cloning; audio alone or cross-lingual output extracts speaker timbre without carrying over the reference language.
- **Local checkpoint import**: Imports matching `config.json` and `.safetensors` files and converts them locally to Q4. Base checkpoints accept optional references; CustomVoice checkpoints use their trained speaker directly with no reference audio.

Supports Chinese, English, Japanese, Korean, German, French, Russian, Portuguese, Spanish, and Italian.

## Quick start

1. On **Models**, install the **Qwen3-TTS-0.6B** components, and download **Qwen3-TTS-0.6B Q4** on **Voices**.
2. Tap the official voice directly, or tap **Clone voice** to add a reference recording.
3. On **Create**, select the output language, choose **Full audio** or **Stream**, enter text, and generate.

## Performance and device fit

Works on Android 11+ ARM64 devices, with Vulkan GPU acceleration typically requiring Android 12+, CPU fallback, and Snapdragon NPU acceleration. Outputs 24 kHz audio with streaming playback.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3 in cloning mode, where an RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 1.105 | 0.781 |
| GPU + NPU | 0.991 | 0.707 |
