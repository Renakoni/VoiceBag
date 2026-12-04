Ming-TTS 0.5B stands out for its built-in voice library and expressive delivery controls. It ships with 93 official Chinese and English voices, supports single-clip cloning, speed, pitch, volume, seven emotions, Cantonese and Sichuanese dialects, freeform reading instructions, and streaming playback.

## What to download

Ming-TTS has the largest storage footprint, so downloads are split by feature:

| Where and what | Size | Purpose |
|---|---:|---|
| Models · Inference bridge | ~18.5 MB | Required |
| Voices · Official voice weights | ~3.12 GB | Required base model plus 93 built-in official voices |
| Models · Voice cloning resources | ~2.11 GB | Optional; only needed if you clone voices from your own recordings |
| Models · Inference acceleration pack | ~408 MB | Optional; enables Snapdragon Hexagon HTP acceleration for much faster long-form synthesis |

> Skip the 2.11 GB **Voice cloning resources** pack if you only plan to use the 93 official voices or design voices with reading instructions.

## Voice modes and reference input

- **Official voices**: Tap the Ming-TTS row under **Official** on the Voices tab, or tap **Official voices** inside the voice card on Create, to search all 93 presets by name, description, or language. Many voices include emotion variants. When an official preset is active, Advanced settings only show Random seed and Output language.
- **Zero-shot cloning**: After installing **Voice cloning resources**, tap **Clone voice** on Voices, pick Ming-TTS, and supply 1 reference recording plus its matching transcript. Only one clip is supported per request, and cloned voices unlock all Delivery controls and Reading instructions.
- **Instruction-designed voice**: In Advanced settings under **Reading instruction**, describe the voice and delivery you want and turn **Keep the selected voice** off. Ming synthesizes a voice directly from your description without reading the reference clip.

Supports Chinese, Japanese, and English, defaulting to **Follow text**. Output language is skipped while a dialect is active.

## Quick start

1. On **Models**, install **Inference bridge**, plus **Inference acceleration pack** on supported Snapdragon devices.
2. Open **Voices** and download **Official voice weights** for **Ming-TTS 0.5B**.
3. Tap the Ming-TTS row once downloaded and choose an official voice to jump straight to **Create**.
4. Enter text, switch between **Full audio** and **Stream** beside the generate button if you want, and generate.

## Performance and device fit

Works on Android 11+ ARM64 devices with CPU, WebGPU, and Snapdragon NPU acceleration, outputting 44.1 kHz audio with streaming playback. Full installation with cloning resources takes around 5.6 GB.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3:

- GPU only: short RTF ~1.82, long RTF ~1.06.
- GPU + NPU with the acceleration pack installed: short RTF ~1.60, long RTF ~0.57, over 45% faster on long text. The first NPU run compiles and caches a ~205 MB graph in about 17 seconds, then reuses it.
