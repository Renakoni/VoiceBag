Ported from inclusionAI's open-source [Ming-3.0-tts](https://github.com/inclusionAI/Ming-3.0-tts), a 0.5B speech model from Ant Group's Ming family built for expressive speech synthesis out of the box. It combines a large built-in speaker library with emotion, dialect, and freeform reading-instruction controls. VoiceBox brings all 93 official Chinese and English voices, single-clip cloning, and streaming playback locally to Android.

## Voices and usage

- **Official voices**: Includes 93 built-in voices, many with emotion variants, searchable by keyword and language on **Voices** or from the Create voice card.
- **Zero-shot cloning**: Tap **Clone voice** on **Voices** and add 1 reference recording with its transcript to clone a voice. If you only use official voices, you can skip **Voice cloning resources** on **Models**.
- **Instruction-designed voice**: Without a reference clip, you can describe the voice and tone you want directly through a reading instruction.

Supports Chinese, Japanese, English, Cantonese, and Sichuanese.

## Quick start

1. On **Models**, install the **Ming-TTS 0.5B** components, and download **Official voice weights** under **Official** on **Voices**.
2. Tap the official entry to pick a built-in voice, or create a cloned voice.
3. On **Create**, enter text, choose **Full audio** or **Stream**, and generate.

> The first Snapdragon NPU run compiles and caches a ~205 MB graph in about 17 seconds, then reuses it.

## Performance and device fit

Works on Android 11+ ARM64 devices with CPU, WebGPU, and Snapdragon NPU acceleration, outputting 44.1 kHz audio with streaming playback.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 1.821 | 1.055 |
| GPU + NPU | 1.599 | 0.574 |
