OmniVoice is a multilingual cloning and voice-design model built for Qualcomm Snapdragon devices. It supports 9 languages, zero-shot cloning, structured voice attributes including 10 English accents and 12 Chinese dialects, target duration control, and automatic splitting for long text.

> **Hardware requirement**: OmniVoice requires Android 12+, a Qualcomm Snapdragon QNN GPU, and **GPU acceleration** turned on in Settings; CPU fallback is not supported. Snapdragon NPU acceleration is strongly recommended, speeding up generation by over 3×.

## What to download

| Where and what | Size | Purpose |
|---|---:|---|
| Models · Inference bridge | ~2.8 MB | Required |
| Models · OmniVoice voice cloning encoders | ~482 MB | Required before generating |
| Voices · OmniVoice | Official FP16 weights | Required; downloads weights only, with no standalone default voice |

## Voice modes and reference input

- **Cloned voice required**: OmniVoice does not ship a ready-to-play official preset. After downloading the weights on **Voices**, tap **Clone voice**, pick OmniVoice as the base, and supply both reference audio and its matching transcript.
- **Voice design**: When an OmniVoice voice is active on **Create**, a **Voice design** row appears inside the voice card. Enter comma-separated attributes, picking at most one from each group; English accents and Chinese dialects cannot be combined:
  - **Gender**: `male`, `female`
  - **Age**: `child`, `teenager`, `young adult`, `middle-aged`, `elderly`
  - **Pitch**: `very low pitch`, `low pitch`, `moderate pitch`, `high pitch`, `very high pitch`
  - **Style**: `whisper`
  - **English accents**: `american accent`, `british accent`, `australian accent`, `chinese accent`, `canadian accent`, `indian accent`, `korean accent`, `portuguese accent`, `russian accent`, `japanese accent`
  - **Chinese dialects**: `河南话`, `陕西话`, `四川话`, `贵州话`, `云南话`, `桂林话`, `济南话`, `石家庄话`, `甘肃话`, `宁夏话`, `青岛话`, `东北话`

Supports Auto-detect plus Chinese, English, Japanese, Korean, German, Spanish, French, Italian, and Russian via the language menu beside the generate button.

## Quick start

1. Turn on **GPU acceleration** in **Settings**, and **NPU acceleration** if your Snapdragon chip supports it.
2. On **Models**, install **Inference bridge** and **OmniVoice voice cloning encoders**.
3. Open **Voices**, download **OmniVoice**, then tap **Clone voice**, pick OmniVoice, add a ~5-second recording plus its transcript, and save.
4. On **Create**, pick that voice, optionally set **Voice design** such as `female, young adult, high pitch, British accent`, enter text, and tap **Generate speech**.

## Performance and device fit

Outputs 24 kHz audio in full-audio mode only, without streaming playback.

Reference speeds on a Xiaomi 14 with Snapdragon 8 Gen 3 at the default 32 steps:

- GPU only via QNN GPU: short RTF ~2.92, long RTF ~3.44.
- GPU + NPU via QNN GPU and Hexagon HTP: short RTF ~0.88, long RTF ~1.02—over 3.3× faster and close to real time.

If your Snapdragon phone supports NPU acceleration and you want accent, dialect, or exact duration control, OmniVoice shines. On GPU-only devices, VoxCPM 1.5, CosyVoice3, or Qwen3-TTS will feel much quicker.
