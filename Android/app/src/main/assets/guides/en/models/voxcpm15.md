VoxCPM 1.5 focuses on fast, clean 44.1 kHz Chinese and English speech. It supports streaming playback, an out-of-the-box default voice, zero-shot voice cloning, and keeps tuning simple with just two controls: CFG guidance strength and sampling steps.

## What to download

| Where and what | Size | Purpose |
|---|---:|---|
| Models · Inference bridge | ~3.8 MB | Required |
| Models · Basic resources | ~86 MB to 527 MB | Required; compatible Snapdragon Hexagon devices include the NPU acceleration pack, making this larger |
| Voices · VoxCPM 1.5 | Official Q8_0 weights | Required; ready to generate immediately after download |

## Voice modes and reference input

- **Default built-in voice**: Tap the official **VoxCPM 1.5** voice directly, or leave both reference audio and transcript blank in Clone voice to use the default voice.
- **Zero-shot cloning**: Reference audio and transcript are paired—whenever you attach reference audio, you must also enter its accurate transcript.
- **Recording tip**: Use 3 to 10 seconds of clean speech. When Snapdragon NPU acceleration is enabled, avoid ultra-short ~100 ms or truncated clips, which can stop the worker unexpectedly.

Supports Chinese and English automatically from your input text; no manual output language picker is needed.

## Quick start

1. On **Models**, install **Inference bridge** and **Basic resources**.
2. Open **Voices** and download **VoxCPM 1.5**.
3. Tap the official voice to test the built-in voice right away, or tap **Clone voice**, choose VoxCPM 1.5, add reference audio plus its transcript, and save.
4. On **Create**, enter Chinese or English text, choose **Full audio** or **Stream**, and generate.

## Performance and device fit

Requires Android 12+ ARM64. Supports CPU, OpenCL GPU, and Snapdragon NPU acceleration, outputting 44.1 kHz WAV with streaming playback.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3:

- GPU via OpenCL: short RTF ~0.86, long RTF ~0.87—already faster than real time.
- GPU + NPU via OpenCL and HTP: short RTF ~0.50, long RTF ~0.46, roughly 45% faster again.

> Very long single inputs can exceed the model context limit. If VoxCPM reports it could not finish the text, split it into shorter paragraphs.
