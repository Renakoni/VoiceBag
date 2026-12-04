Fun-CosyVoice3-0.5B is a fast multilingual model that runs faster than real time on GPU alone. It supports 9 languages, zero-shot cloning, streaming playback, natural-language synthesis instructions, and automatic splitting for long passages.

## What to download

| Where and what | Size | Purpose |
|---|---:|---|
| Models · Inference bridge | ~13.3 MB | Required |
| Models · Cloning encoders | ~998 MB | Required for extracting features from cloned reference recordings |
| Voices · Fun-CosyVoice3-0.5B Q4 | Official Q4 weights | Required; bundles an official reference voice so you can test right away |

## Voice modes and reference input

- **Official voice**: After downloading **Fun-CosyVoice3-0.5B Q4**, tap it to generate immediately using the bundled official reference. This entry does not accept custom reference edits.
- **Zero-shot cloning**: Tap **Clone voice**, choose Fun-CosyVoice3-0.5B Q4 as the base, and supply both reference audio and its matching transcript. The first run with a new recording extracts and caches speaker features; later runs reuse the cache.
- **Synthesis instruction**: Open **Advanced settings** on the Create tab and write a short style instruction, such as "read slowly in a cheerful tone".

Supports Chinese, English, Japanese, Korean, German, Spanish, French, Italian, and Russian automatically from the text; no manual output language menu is needed.

## Quick start

1. On **Models**, install **Inference bridge** and **Cloning encoders**.
2. Open **Voices** and download **Fun-CosyVoice3-0.5B Q4**.
3. Tap the official voice to try it immediately, or tap **Clone voice** and add a ~5-second recording with its transcript.
4. On **Create**, enter text, pick **Full audio** or **Stream**, and generate.

## Performance and device fit

Requires Android 12+ ARM64. Supports CPU, OpenCL GPU, and optional Hexagon HTP, outputting 24 kHz audio with streaming support.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3:

- GPU via Adreno OpenCL: short RTF ~0.73, long RTF ~0.61. The very first run takes longer while building the OpenCL shape cache; later runs are fast.
- GPU + NPU: short RTF ~0.87, long RTF ~0.65. On flagship Adreno GPUs such as the Xiaomi 14, pure GPU is slightly faster than GPU + NPU.
