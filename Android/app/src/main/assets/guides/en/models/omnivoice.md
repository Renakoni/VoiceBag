Ported from the k2-fsa open-source [OmniVoice](https://github.com/k2-fsa/OmniVoice) project, released with contributions from Xiaomi's speech team. Built on a non-autoregressive iterative unmasking architecture, it generates segments in parallel and stands out for structured voice-attribute design across 12 Chinese dialects and 10 English accents. VoiceBox runs the official `FP16` weights with Qualcomm Snapdragon QNN acceleration across 9 languages, zero-shot cloning, and automatic long-text splitting.

> Requires Android 12+ with a Qualcomm Snapdragon QNN GPU and **GPU acceleration** turned on in **Settings**. CPU fallback is not supported.

## Voices and usage

- **Zero-shot cloning**: OmniVoice has no standalone default preset. After downloading its weights, tap **Clone voice** and provide reference audio with its matching transcript.
- **Voice design**: Open **Voice design** inside the Create voice card and enter comma-separated attributes, picking at most one per group; English accents and Chinese dialects cannot be combined:
  - **Gender**: `male`, `female`
  - **Age**: `child`, `teenager`, `young adult`, `middle-aged`, `elderly`
  - **Pitch**: `very low pitch`, `low pitch`, `moderate pitch`, `high pitch`, `very high pitch`
  - **Style**: `whisper`
  - **English accents**: `american accent`, `british accent`, `australian accent`, `chinese accent`, `canadian accent`, `indian accent`, `korean accent`, `portuguese accent`, `russian accent`, `japanese accent`
  - **Chinese dialects**: `河南话`, `陕西话`, `四川话`, `贵州话`, `云南话`, `桂林话`, `济南话`, `石家庄话`, `甘肃话`, `宁夏话`, `青岛话`, `东北话`

Supports Chinese, English, Japanese, Korean, German, Spanish, French, Italian, and Russian.

## Quick start

1. Enable **GPU acceleration** in **Settings**, plus **NPU acceleration** if your Snapdragon chip supports it.
2. On **Models**, install the **OmniVoice** components, and download **OmniVoice** weights on **Voices**.
3. Tap **Clone voice**, pick OmniVoice, add reference audio with its transcript, and save.
4. On **Create**, pick that voice, optionally set **Voice design**, enter text, and tap **Generate speech**.

## Performance and device fit

Outputs 24 kHz audio in full-audio mode only.

Reference benchmark on a Xiaomi 14 with Snapdragon 8 Gen 3, where an RTF below 1.0 means faster than real time:

| Path | Short RTF | Long RTF |
|---|---:|---:|
| GPU | 2.917 | 3.436 |
| GPU + NPU | 0.879 | 1.019 |

Enabling Snapdragon NPU speeds up generation by over 3×; on GPU-only devices, other models are much faster for daily use.
